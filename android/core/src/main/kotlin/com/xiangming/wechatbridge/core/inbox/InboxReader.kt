package com.xiangming.wechatbridge.core.inbox

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class ReadyItem(
    val id: UUID,
    val batchId: UUID,
    val displayName: String,
    val file: File,
    val byteCount: Long,
    val contentType: String?,
    val createdAt: Instant,
    /** Where the batch this item belongs to came from. */
    val action: ShareAction,
)

data class ReadyBatch(
    val id: UUID,
    val directory: File,
    val createdAt: Instant,
    val action: ShareAction,
    val items: List<ReadyItem>,
    val outcome: BatchOutcome?,
    val targetName: String? = null,
    val chatName: String? = null,
    val sceneId: String? = null,
    val sceneName: String? = null,
    /**
     * True when this very load had to write `state.json` — the one durable
     * signal that no run of the app has ever processed this batch.
     */
    val isFirstSeen: Boolean,
) {
    val byteCount: Long get() = items.sumOf { it.byteCount }
}

/**
 * The app's half of the inbox protocol: read `ready/`, never touch `staging/`.
 *
 * Removal is always a permanent delete: Android has no Trash to move a batch
 * into (iOS uses `.delete` too). [clock] supplies the default `now`.
 */
class InboxReader(
    val inbox: Inbox,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * Newest batch first. A batch whose manifest is missing, unreadable or
     * written by a newer schema is skipped rather than partially shown.
     *
     * Reading is also what initialises a batch: one without `state.json` gets
     * it written here, and comes back with `isFirstSeen = true`.
     */
    fun loadBatches(): List<ReadyBatch> = batches(initializing = true)

    fun batch(directory: File): ReadyBatch? = batch(directory, initializing = true)

    /** Every batch's payload in bytes. Does not spend `isFirstSeen`. */
    fun totalByteCount(): Long = batches(initializing = false).sumOf { it.byteCount }

    /** [targetName] is only ever written, never cleared. */
    @Throws(IOException::class)
    fun recordOutcome(outcome: BatchOutcome, batchId: UUID, targetName: String? = null) {
        mutateState(batchId) { it.withOutcome(outcome, targetName) }
    }

    /** Writes the scene/group snapshot independently of the delivery outcome. */
    @Throws(IOException::class)
    fun recordContext(
        batchId: UUID,
        chatName: String? = null,
        sceneId: String? = null,
        sceneName: String? = null,
    ) {
        mutateState(batchId) { it.withContext(chatName, sceneId, sceneName) }
    }

    fun state(batchId: UUID): BatchState? = state(directory(batchId))

    // region Removal

    /** Deletes a whole batch. Throws if it is not there. */
    @Throws(IOException::class)
    fun discard(batchId: UUID) {
        InboxFiles.removeTree(directory(batchId))
    }

    /** Removes one item and rewrites the manifest; the batch goes once its last item does. */
    @Throws(IOException::class)
    fun discard(item: ReadyItem) {
        val directory = directory(item.batchId)
        val manifest = manifest(directory)
            ?: throw InboxException.ManifestUnreadable(BatchStaging.MANIFEST_FILE_NAME)

        val remaining = manifest.items.filter { it.id != item.id }
        if (remaining.isEmpty()) {
            InboxFiles.removeTree(directory)
            return
        }

        InboxFiles.removeTree(item.file.parentFile)
        InboxFiles.writeAtomically(
            File(directory, BatchStaging.MANIFEST_FILE_NAME),
            manifest.copy(items = remaining).encode(),
        )
    }

    @Throws(IOException::class)
    fun discardAll() {
        for (batch in batches(initializing = false)) discard(batch.id)
    }

    /**
     * Ages out history the user has finished with; returns how many batches
     * went. A non-positive window means "keep forever" (the 「从不」 option).
     * [excluding] and collect batches still awaiting their outcome are kept.
     */
    fun pruneHistory(
        olderThan: Duration,
        now: Instant = clock.instant(),
        excluding: Set<UUID> = emptySet(),
    ): Int {
        if (olderThan.isNegative || olderThan.isZero) return 0
        var removed = 0
        for (batch in batches(initializing = false)) {
            if (batch.id in excluding) continue
            if (batch.action == ShareAction.COLLECT && batch.outcome == null) continue
            if (Duration.between(batch.createdAt, now) <= olderThan) continue
            if (runCatching { discard(batch.id) }.isSuccess) removed++
        }
        return removed + pruneUnreadable(olderThan, now)
    }

    /** `RelayStore.pruneHistory(retentionDays:)`: 0 or less keeps everything. */
    fun pruneHistory(
        retentionDays: Int,
        now: Instant = clock.instant(),
        excluding: Set<UUID> = emptySet(),
    ): Int = if (retentionDays <= 0) 0 else pruneHistory(Duration.ofDays(retentionDays.toLong()), now, excluding)

    /**
     * Debris no [ReadyBatch] can be built from (a truncated manifest, files
     * deleted by hand). A manifest from a *newer* schema is left alone, and an
     * unknown age counts as "just arrived".
     */
    private fun pruneUnreadable(olderThan: Duration, now: Instant): Int {
        var removed = 0
        for (directory in InboxFiles.children(inbox.ready)) {
            if (batch(directory, initializing = false) != null) continue
            val decoded = runCatching {
                BatchManifest.decode(File(directory, BatchStaging.MANIFEST_FILE_NAME).readBytes())
            }.getOrNull()
            if (decoded != null && decoded.schemaVersion > BatchManifest.CURRENT_SCHEMA_VERSION) continue
            val attributes = runCatching {
                Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull()
            if (attributes != null && !attributes.isDirectory) continue
            val created = decoded?.createdAt ?: attributes?.creationTime()?.toInstant() ?: now
            if (Duration.between(created, now) <= olderThan) continue
            if (runCatching { InboxFiles.removeTree(directory) }.isSuccess) removed++
        }
        return removed
    }

    // endregion

    // region Intent

    /**
     * Reads and immediately deletes the batch's one-shot request, so it can
     * never replay. A stale one is consumed too and reported as expired.
     */
    fun consumeIntent(batchId: UUID, now: Instant = clock.instant()): ConsumedIntent {
        val file = File(directory(batchId), BatchIntent.FILE_NAME)
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return ConsumedIntent.None
        file.delete()
        val intent = runCatching { BatchIntent.decode(bytes) }.getOrNull()
            ?.takeIf { it.schemaVersion <= BatchIntent.CURRENT_SCHEMA_VERSION }
            ?: return ConsumedIntent.None
        return if (intent.isFresh(now)) ConsumedIntent.Ready(intent) else ConsumedIntent.Expired(intent)
    }

    /** The one read that leaves `intent.json` in place (to resolve a legacy manifest's action). */
    private fun peekIntent(directory: File): BatchIntent? =
        runCatching { BatchIntent.decode(File(directory, BatchIntent.FILE_NAME).readBytes()) }.getOrNull()
            ?.takeIf { it.schemaVersion <= BatchIntent.CURRENT_SCHEMA_VERSION }

    // endregion

    // region Files

    private fun batches(initializing: Boolean): List<ReadyBatch> =
        InboxFiles.children(inbox.ready)
            .mapNotNull { batch(it, initializing) }
            .sortedByDescending { it.createdAt }

    private fun batch(directory: File, initializing: Boolean): ReadyBatch? {
        val manifest = manifest(directory) ?: return null

        val stored = state(directory)
        val requested = if (stored == null) peekIntent(directory) else null
        val state = stored ?: BatchState.initial(manifest, requested?.action, requested?.targetDisplayName)
        // Best effort: a refused write still shows the files and re-derives next time.
        if (stored == null && initializing) runCatching { write(state, directory) }

        val action = state.action ?: manifest.action
        val items = manifest.items.mapNotNull { item ->
            val file = resolveItem(directory, item.relativePath) ?: return@mapNotNull null
            // A manifest entry without its file is debris, not a batch to advertise.
            if (!file.exists()) return@mapNotNull null
            ReadyItem(
                id = item.id,
                batchId = manifest.batchId,
                displayName = item.displayName,
                file = file,
                byteCount = item.byteCount,
                contentType = item.contentType,
                createdAt = manifest.createdAt,
                action = action,
            )
        }
        if (items.isEmpty()) return null
        return ReadyBatch(
            id = manifest.batchId,
            directory = directory,
            createdAt = manifest.createdAt,
            action = action,
            items = items,
            outcome = state.outcome,
            targetName = state.targetName,
            chatName = state.chatName,
            sceneId = state.sceneId,
            sceneName = state.sceneName,
            isFirstSeen = stored == null && initializing,
        )
    }

    /** A `relativePath` that escapes the batch directory is ignored, not followed. */
    private fun resolveItem(directory: File, relativePath: String): File? {
        val base = directory.toPath().toAbsolutePath().normalize()
        val resolved = runCatching { base.resolve(relativePath).normalize() }.getOrNull() ?: return null
        if (resolved == base || !resolved.startsWith(base)) return null
        return File(directory, relativePath)
    }

    private fun directory(batchId: UUID): File = File(inbox.ready, batchId.directoryName())

    private fun manifest(directory: File): BatchManifest? =
        runCatching { BatchManifest.decode(File(directory, BatchStaging.MANIFEST_FILE_NAME).readBytes()) }
            .getOrNull()
            ?.takeIf { it.schemaVersion <= BatchManifest.CURRENT_SCHEMA_VERSION }

    private fun state(directory: File): BatchState? =
        runCatching { BatchState.decode(File(directory, BatchState.FILE_NAME).readBytes()) }
            .getOrNull()
            ?.takeIf { it.schemaVersion <= BatchState.CURRENT_SCHEMA_VERSION }

    private fun write(state: BatchState, directory: File) {
        InboxFiles.writeAtomically(File(directory, BatchState.FILE_NAME), state.encode())
    }

    /** Read-modify-write against the file, so concurrent updates cannot lose one another. */
    private fun mutateState(batchId: UUID, transform: (BatchState) -> BatchState) {
        synchronized(stateLock) {
            val directory = directory(batchId)
            val manifest = manifest(directory)
                ?: throw InboxException.ManifestUnreadable(BatchStaging.MANIFEST_FILE_NAME)
            val current = state(directory) ?: BatchState.initial(manifest)
            write(transform(current), directory)
        }
    }

    // endregion

    private companion object {
        /** Serialises in-process read-modify-write of `state.json` across readers. */
        val stateLock = Any()
    }
}

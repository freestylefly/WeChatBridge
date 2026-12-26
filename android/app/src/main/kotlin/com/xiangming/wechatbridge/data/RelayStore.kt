package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.collection.BatchCollectionLedger
import com.xiangming.wechatbridge.core.inbox.BatchOutcome
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.InboxReader
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.summary.RelayFiles
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.receive.CollectMarker
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Where a batch stands with respect to delivery, from its `state.json` outcome. */
enum class DeliveryStatus {
    /** No outcome yet: waiting in the relay. */
    PENDING,
    DELIVERED,
    COPIED,
    FAILED,
    EXPIRED,
    ;

    companion object {
        fun of(outcome: BatchOutcome?): DeliveryStatus = when (outcome?.kind) {
            null -> PENDING
            BatchOutcome.Kind.DELIVERED -> DELIVERED
            BatchOutcome.Kind.COPIED -> COPIED
            BatchOutcome.Kind.FAILED -> FAILED
            BatchOutcome.Kind.EXPIRED -> EXPIRED
        }
    }
}

/** One relay card: the batch, its (possibly not yet computed) summary, and its standing. */
data class RelayEntry(
    val batch: ReadyBatch,
    val summary: RelaySummary?,
    /** A member of a collection that has not been delivered yet. */
    val isCollecting: Boolean,
) {
    val id: UUID get() = batch.id
    val delivery: DeliveryStatus get() = DeliveryStatus.of(batch.outcome)
    val isDelivered: Boolean get() = delivery == DeliveryStatus.DELIVERED
}

/**
 * The relay's list, and the only writer of `ready/` and the collection ledger
 * in the app. The receiver adds batches; everything that removes or annotates
 * one goes through here. Port of iOS `RelayStore`.
 *
 * All disk work runs on [ioDispatcher] behind one [Mutex]; state is published
 * through [StateFlow]s. Fire-and-forget calls ([refresh], [delete], [start])
 * run in [scope], which should outlive screens (the app's process scope).
 *
 * How `:app` keeps the list fresh (there is no App Group observer on Android,
 * the receiver runs in the same process):
 * - after `UriImporter` returns `ImportOutcome.Saved`, the receiver calls
 *   `(application as App).container.relayStore.refresh()`;
 * - `MainActivity` calls [refresh] on `ON_START` and [flushDeletion] on `ON_STOP`
 *   (iOS commits on background: a deleted batch must not come back because the
 *   undo timer never fired);
 * - [start] runs once per process (AppContainer does this).
 */
class RelayStore(
    val inbox: Inbox,
    /** `cacheDir/Relay`: unpacked archives ([RelayFiles.root] is pointed here). */
    private val relayFilesRoot: File,
    /** `cacheDir/deliveries`: copies handed out through the FileProvider. */
    private val deliveriesDirectory: File,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.systemUTC(),
    private val summaryCache: SummaryCache = SummaryCache(),
    private val undoWindow: Duration = UNDO_WINDOW,
    private val deliveryLifetime: java.time.Duration = DELIVERY_LIFETIME,
) {
    private val reader = InboxReader(inbox, clock)
    private val lock = Mutex()

    /** Guarded by [lock]. */
    private var ledgerValue: BatchCollectionLedger? = null
    private val summarizing = mutableSetOf<UUID>()
    private var deletionJob: Job? = null

    private val all = MutableStateFlow<List<RelayEntry>>(emptyList())
    private val _entries = MutableStateFlow<List<RelayEntry>>(emptyList())
    private val _pendingDeletion = MutableStateFlow<Set<UUID>>(emptySet())
    private val _ledger = MutableStateFlow(BatchCollectionLedger())
    private val _collections = MutableStateFlow<List<BatchCollection>>(emptyList())
    private val _lastError = MutableStateFlow<Throwable?>(null)

    /** Visible cards, newest first; batches awaiting deletion are hidden. */
    val entries: StateFlow<List<RelayEntry>> = _entries.asStateFlow()

    /** Hidden from [entries] and deleted when the undo window closes. */
    val pendingDeletion: StateFlow<Set<UUID>> = _pendingDeletion.asStateFlow()

    /** A snapshot copy; mutate only through this store. */
    val ledger: StateFlow<BatchCollectionLedger> = _ledger.asStateFlow()

    /** Collections still in play (not delivered, not empty). */
    val collections: StateFlow<List<BatchCollection>> = _collections.asStateFlow()

    /** The last failure, for the UI to map to a message. Cleared by [clearError]. */
    val lastError: StateFlow<Throwable?> = _lastError.asStateFlow()

    init {
        RelayFiles.root = relayFilesRoot
    }

    fun entry(id: UUID): RelayEntry? = all.value.firstOrNull { it.id == id }

    fun entries(ids: List<UUID>): List<RelayEntry> = ids.mapNotNull(::entry)

    fun clearError() {
        _lastError.value = null
    }

    // region Loading

    /** Fire-and-forget [reload]: what the receiver and `ON_START` call. */
    fun refresh() {
        scope.launch { reload() }
    }

    suspend fun reload() {
        withContext(ioDispatcher) { lock.withLock { reloadLocked() } }
        summarizeMissing()
    }

    /** Once per process: load, then age out history and debris. */
    fun start(retentionDays: suspend () -> Int) {
        scope.launch {
            reload()
            pruneHistory(retentionDays())
        }
    }

    private fun reloadLocked() {
        runCatching { inbox.prepareDirectories() }.onFailure { _lastError.value = it }
        val ledger = ledgerLocked()
        val batches = reader.loadBatches()
        ingestMarkedLocked(batches, ledger)
        val known = all.value.associate { it.id to it.summary }
        all.value = batches.map { batch ->
            RelayEntry(batch, known[batch.id] ?: summaryCache.cached(batch), isCollecting(batch.id, ledger))
        }
        publishLocked()
    }

    /** 「分批收集」 batches join the open collection, oldest first. */
    private fun ingestMarkedLocked(batches: List<ReadyBatch>, ledger: BatchCollectionLedger) {
        val ids = unseenMarked(batches.map { it.directory }, ledger.seenBatchIDs)
        if (ids.isEmpty()) return
        for (id in ids) ledger.append(id, clock.instant())
        saveLedgerLocked()
    }

    /**
     * Parsing reads whole archives, so it runs on [ioDispatcher], one batch at
     * a time, and is cached beside the batch for every later launch.
     */
    private fun summarizeMissing() {
        val missing = synchronized(summarizing) {
            all.value.filter { it.summary == null && it.id !in summarizing }
                .map { it.batch }
                .also { list -> summarizing += list.map { it.id } }
        }
        if (missing.isEmpty()) return
        scope.launch(ioDispatcher) {
            for (batch in missing) {
                val summary = runCatching { summaryCache.make(batch) }.getOrNull()
                lock.withLock {
                    // A batch deleted meanwhile must not get its directory back.
                    if (summary != null && batch.directory.isDirectory) {
                        summaryCache.store(summary, batch)
                        all.update { list -> list.map { if (it.id == batch.id) it.copy(summary = summary) else it } }
                        publishLocked()
                    }
                }
                synchronized(summarizing) { summarizing -= batch.id }
            }
        }
    }

    /**
     * History older than the user's retention goes, except anything a
     * collection still needs; then leftovers: staging debris, unpacked copies
     * whose batch is gone, and old delivery packages. 0 keeps all history.
     */
    suspend fun pruneHistory(retentionDays: Int) {
        withContext(ioDispatcher) {
            lock.withLock {
                val now = clock.instant()
                if (retentionDays > 0) {
                    val ledger = ledgerLocked()
                    val removed = reader.pruneHistory(retentionDays, now, ledger.protectedBatchIDs)
                    if (removed > 0) reloadLocked()
                }
                runCatching { inbox.pruneStaging(now = now) }
                cleanCachesLocked()
                cleanDeliveries(now)
            }
        }
    }

    /** Unpacked copies whose batch is gone. */
    private fun cleanCachesLocked() {
        val live = all.value.map { RelayFiles.directory(it.id).name }.toSet()
        for (child in relayFilesRoot.listFiles().orEmpty()) {
            if (child.name !in live) child.deleteRecursively()
        }
    }

    /** A target may still be reading a recent package, so only old ones go. */
    private fun cleanDeliveries(now: Instant) {
        for (child in deliveriesDirectory.listFiles().orEmpty()) {
            val newest = newestModification(child) ?: Instant.MIN
            if (java.time.Duration.between(newest, now) > deliveryLifetime) child.deleteRecursively()
        }
    }

    // endregion

    // region Deleting, with a short undo window

    fun delete(ids: Set<UUID>) {
        if (ids.isEmpty()) return
        _pendingDeletion.update { it + ids }
        publish()
        deletionJob?.cancel()
        deletionJob = scope.launch {
            delay(undoWindow)
            commitPending()
        }
    }

    fun undoDeletion() {
        deletionJob?.cancel()
        deletionJob = null
        _pendingDeletion.value = emptySet()
        publish()
    }

    /** Deletes whatever is pending now, without waiting for the timer. */
    suspend fun commitDeletion() {
        deletionJob?.cancel()
        deletionJob = null
        commitPending()
    }

    /** Fire-and-forget [commitDeletion], for `ON_STOP`. */
    fun flushDeletion() {
        if (_pendingDeletion.value.isEmpty()) return
        scope.launch { commitDeletion() }
    }

    private suspend fun commitPending() {
        val ids = _pendingDeletion.value
        if (ids.isEmpty()) return
        withContext(ioDispatcher) {
            lock.withLock {
                val ledger = ledgerLocked()
                for (id in ids) {
                    try {
                        // Gone already (a commit cut short and retried): nothing to undo.
                        if (File(inbox.ready, id.toString().uppercase()).exists()) reader.discard(id)
                        RelayFiles.remove(id)
                        for (collection in ledger.collections.filter { id in it.batchIDs }) {
                            runCatching { ledger.remove(id, collection.id) }
                        }
                    } catch (e: Exception) {
                        _lastError.value = e
                    }
                }
                _pendingDeletion.update { it - ids }
                saveLedgerLocked()
                reloadLocked()
            }
        }
    }

    // endregion

    // region Delivery bookkeeping

    suspend fun markDelivered(
        ids: List<UUID>,
        targetName: String,
        detail: String?,
        chatName: String? = null,
        sceneId: String? = null,
        sceneName: String? = null,
    ) {
        recordOutcome(ids, BatchOutcome.Kind.DELIVERED, targetName, detail) { id ->
            reader.recordContext(id, chatName, sceneId, sceneName)
        }
    }

    /** A failure or cancellation the history should show. */
    suspend fun markFailed(ids: List<UUID>, targetName: String?, detail: String?) {
        recordOutcome(ids, BatchOutcome.Kind.FAILED, targetName, detail) {}
    }

    private suspend fun recordOutcome(
        ids: List<UUID>,
        kind: BatchOutcome.Kind,
        targetName: String?,
        detail: String?,
        extra: (UUID) -> Unit,
    ) {
        withContext(ioDispatcher) {
            lock.withLock {
                val outcome = BatchOutcome(kind, detail, clock.instant())
                for (id in ids) {
                    runCatching {
                        reader.recordOutcome(outcome, id, targetName)
                        extra(id)
                    }.onFailure { _lastError.value = it }
                }
                reloadLocked()
            }
        }
    }

    // endregion

    // region Collections

    /** Adds to the collection being gathered, starting one if none is. */
    suspend fun addToCollection(id: UUID) = editLedger { it.append(id, clock.instant()) }

    suspend fun removeFromCollection(batchId: UUID, collection: UUID) = editLedger { it.remove(batchId, collection) }

    suspend fun renameCollection(id: UUID, name: String) = editLedger { it.rename(id, name) }

    suspend fun forgetCollection(id: UUID) = editLedger { it.forget(id) }

    /** Makes this the collection 「分批收集」 adds to; a no-op when it already is. */
    suspend fun resumeCollection(id: UUID) = editLedger { if (it.current?.id != id) it.resume(id) }

    /** Freezes the collection and returns its members, or null (see [lastError]). */
    suspend fun beginCollectionDelivery(id: UUID): List<UUID>? {
        var ids: List<UUID>? = null
        editLedger { ids = it.beginDelivery(id) }
        return ids
    }

    /** [detail] is the caller's localized text (iOS: 已投递 / 已取消). */
    suspend fun finishCollectionDelivery(id: UUID, succeeded: Boolean, target: String, detail: String, scene: String?) {
        editLedger { it.finishDelivery(id, succeeded, target, detail, scene) }
    }

    /** Time order, the order a merge reads in. */
    fun orderedBatchIds(collection: BatchCollection): List<UUID> =
        entries(collection.batchIDs)
            .sortedBy { it.summary?.start ?: it.batch.createdAt }
            .map { it.id }

    /** The batch with the latest messages: where the next batch picks up. */
    fun lastBatch(collection: BatchCollection): RelayEntry? = orderedBatchIds(collection).lastOrNull()?.let(::entry)

    fun collectionContaining(batchId: UUID): BatchCollection? =
        _ledger.value.collections.firstOrNull { it.status != BatchCollection.Status.DELIVERED && batchId in it.batchIDs }

    /**
     * The receipt's 「已收第 N 批」: how many batches the collection holding
     * [batchId] has, this one included (iOS `CollectMarker.batchNumber`, read
     * after the batch was taken). Null when no live collection holds it, e.g.
     * a batch detached earlier, which the ledger never collects again.
     */
    fun collectedBatchNumber(batchId: UUID): Int? = collectionContaining(batchId)?.batchIDs?.size

    /** The open collection (the one 「分批收集」 and 「加入收集」 add to), if any. */
    val currentCollection: BatchCollection? get() = _ledger.value.current

    /**
     * Receipt 「加入收集」: [addToCollection] (continues the open collection,
     * or starts one when none is open), then [collectedBatchNumber].
     */
    suspend fun collect(batchId: UUID): Int? {
        addToCollection(batchId)
        return collectedBatchNumber(batchId)
    }

    /**
     * A drop on a collection's page: that collection becomes the open one (as
     * copying its keyword does, `resumeCollection`) and takes [batchId]; then
     * its [collectedBatchNumber]. Null, with nothing changed, when the
     * collection is gone, delivered, being delivered or empty.
     */
    suspend fun joinCollection(batchId: UUID, collectionId: UUID): Int? {
        val target = _ledger.value.collections.firstOrNull { it.id == collectionId } ?: return null
        if (target.status == BatchCollection.Status.DELIVERED || target.status == BatchCollection.Status.DELIVERING) return null
        if (target.batchIDs.isEmpty()) return null
        resumeCollection(collectionId)
        if (currentCollection?.id != collectionId) return null
        return collect(batchId)
    }

    /**
     * The 「分批收集」 entry: the batch was committed with [CollectMarker], so a
     * reload adopts it into the open collection (as every reload does); then
     * its [collectedBatchNumber].
     */
    suspend fun adoptCollected(batchId: UUID): Int? {
        reload()
        return collectedBatchNumber(batchId)
    }

    /** Applies [edit]; a refusal lands in [lastError]. The ledger is saved either way, as on iOS. */
    private suspend fun editLedger(edit: (BatchCollectionLedger) -> Unit) {
        withContext(ioDispatcher) {
            lock.withLock {
                val ledger = ledgerLocked()
                runCatching { edit(ledger) }.onFailure { _lastError.value = it }
                saveLedgerLocked()
                all.update { list -> list.map { it.copy(isCollecting = isCollecting(it.id, ledger)) } }
                publishLocked()
            }
        }
    }

    private val ledgerFile: File get() = File(inbox.root, LEDGER_FILE_NAME)

    private fun ledgerLocked(): BatchCollectionLedger {
        ledgerValue?.let { return it }
        val loaded = try {
            BatchCollectionLedger.load(ledgerFile)
        } catch (e: Exception) {
            _lastError.value = e
            BatchCollectionLedger()
        }
        loaded.recoverInterruptedDeliveries()
        ledgerValue = loaded
        saveLedgerLocked()
        return loaded
    }

    private fun saveLedgerLocked() {
        val ledger = ledgerValue ?: return
        runCatching { ledger.save(ledgerFile) }.onFailure { _lastError.value = it }
    }

    private fun isCollecting(id: UUID, ledger: BatchCollectionLedger): Boolean =
        ledger.collections.any { it.status != BatchCollection.Status.DELIVERED && id in it.batchIDs }

    // endregion

    private fun publishLocked() {
        ledgerValue?.let { ledger ->
            _ledger.value = ledger.copy()
            _collections.value = ledger.collections.filter {
                it.status != BatchCollection.Status.DELIVERED && it.batchIDs.isNotEmpty()
            }
        }
        publish()
    }

    private fun publish() {
        val hidden = _pendingDeletion.value
        _entries.value = all.value.filter { it.id !in hidden }
    }

    companion object {
        val UNDO_WINDOW: Duration = 5.seconds

        /** Same as staging: no target is still reading a package this old. */
        val DELIVERY_LIFETIME: java.time.Duration = java.time.Duration.ofMillis(30.minutes.inWholeMilliseconds)

        /** iOS `CollectMarker.ledgerURL(in:)`: `<inbox>/collections.json`. */
        const val LEDGER_FILE_NAME = "collections.json"

        /**
         * iOS `CollectMarker.unseen`: marked batches the ledger has not taken
         * yet, in the order they landed (directory creation time, then id).
         */
        fun unseenMarked(directories: List<File>, seen: Set<UUID>): List<UUID> =
            directories.mapNotNull { directory ->
                val id = runCatching { UUID.fromString(directory.name) }.getOrNull() ?: return@mapNotNull null
                if (id in seen || !CollectMarker.isMarked(directory)) return@mapNotNull null
                val created = runCatching {
                    Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                        .creationTime().toInstant()
                }.getOrDefault(Instant.MIN)
                Triple(id, created, id.toString().uppercase())
            }
                .sortedWith(compareBy<Triple<UUID, Instant, String>> { it.second }.thenBy { it.third })
                .map { it.first }

        private fun newestModification(root: File): Instant? {
            var newest: Instant? = null
            runCatching {
                Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        consider(attrs.lastModifiedTime().toInstant())
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        consider(attrs.lastModifiedTime().toInstant())
                        return FileVisitResult.CONTINUE
                    }

                    fun consider(time: Instant) {
                        if (newest == null || time.isAfter(newest)) newest = time
                    }
                })
            }
            return newest
        }
    }
}

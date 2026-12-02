package com.xiangming.wechatbridge.core.inbox

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * The receiver's half of the inbox protocol: fill `staging/<batch-id>/`, then
 * publish it with one atomic rename into `ready/`.
 */
data class BatchStaging(
    val batchId: UUID,
    /** `staging/<BATCH-ID>` */
    val directory: File,
) {
    val itemsDirectory: File get() = File(directory, ITEMS_DIRECTORY_NAME)

    /**
     * Creates `items/<item-id>/` and returns the file to copy onto.
     *
     * One directory per item is what lets two attachments called `聊天记录.zip`
     * coexist without either being renamed. [displayName] must already be
     * sanitised (`core/util` DisplayName); a name that would leave the item
     * directory is refused rather than written somewhere unexpected.
     */
    @Throws(IOException::class)
    fun destination(itemId: UUID, displayName: String): File {
        require(isSafeFileName(displayName)) { "Unsafe display name: $displayName" }
        val itemDirectory = File(itemsDirectory, itemId.directoryName())
        Files.createDirectories(itemDirectory.toPath())
        return File(itemDirectory, displayName)
    }

    fun relativePath(itemId: UUID, displayName: String): String =
        "$ITEMS_DIRECTORY_NAME/${itemId.directoryName()}/$displayName"

    /**
     * Publishes the batch and returns its `ready/<batch-id>` directory.
     *
     * The manifest (and the optional intent) are completed inside the staging
     * directory first, so the tree that moves is already self-consistent; the
     * move itself is a single `ATOMIC_MOVE` on the same volume. If anything
     * throws, `ready/` is untouched and the debris stays in `staging/` for
     * [discard] or [Inbox.pruneStaging].
     *
     * [diagnostics] is the already-encoded `diagnostics.json` payload (owned by
     * `core/util`). It is best-effort: losing it must never cost the user the
     * files they just shared.
     */
    @Throws(IOException::class)
    fun commit(
        manifest: BatchManifest,
        diagnostics: ByteArray?,
        intent: BatchIntent?,
        inbox: Inbox,
    ): File {
        InboxFiles.writeAtomically(File(directory, MANIFEST_FILE_NAME), manifest.encode())

        // Written before the rename, so the app can never observe a published
        // batch whose requested action has not arrived yet.
        if (intent != null) {
            val payload = runCatching { intent.encode() }.getOrNull()
            if (payload != null) InboxFiles.writeAtomically(File(directory, BatchIntent.FILE_NAME), payload)
        }

        if (diagnostics != null) {
            runCatching { InboxFiles.writeAtomically(File(directory, DIAGNOSTICS_FILE_NAME), diagnostics) }
        }

        Files.createDirectories(inbox.ready.toPath())
        val destination = File(inbox.ready, batchId.directoryName())
        // `rename(2)` would silently replace an empty directory; Foundation's
        // `moveItem` refuses, and so does this.
        if (Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(destination.path)
        }
        Files.move(directory.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return destination
    }

    /** Best-effort cleanup for a cancelled or failed share. [Inbox.pruneStaging] is the backstop. */
    fun discard() {
        runCatching { InboxFiles.removeTree(directory) }
    }

    companion object {
        const val MANIFEST_FILE_NAME = "manifest.json"
        const val ITEMS_DIRECTORY_NAME = "items"

        /** `ImportDiagnostics.fileName` on Mac / iOS. */
        const val DIAGNOSTICS_FILE_NAME = "diagnostics.json"

        @Throws(IOException::class)
        fun create(inbox: Inbox, batchId: UUID = UUID.randomUUID()): BatchStaging {
            inbox.prepareDirectories()
            val directory = File(inbox.staging, batchId.directoryName())
            Files.createDirectories(File(directory, ITEMS_DIRECTORY_NAME).toPath())
            return BatchStaging(batchId, directory)
        }

        internal fun isSafeFileName(name: String): Boolean =
            name.isNotEmpty() && name != "." && name != ".." &&
                name.none { it == '/' || it == '\u0000' }
    }
}

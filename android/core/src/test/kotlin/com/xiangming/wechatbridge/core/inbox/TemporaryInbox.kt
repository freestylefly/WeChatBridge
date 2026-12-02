package com.xiangming.wechatbridge.core.inbox

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.UUID

/**
 * A throwaway inbox on disk. The protocol is about real filesystem behaviour
 * (atomic renames, same-name collisions, debris), so tests use a real directory.
 */
class TemporaryInbox {
    val root: File = Files.createTempDirectory("wechatbridge-tests-").toFile()
    val inbox = Inbox(File(root, "inbox")).also { it.prepareDirectories() }

    val reader: InboxReader get() = InboxReader(inbox)

    fun tearDown() {
        root.deleteRecursively()
    }

    /** A source file the way a content resolver would hand one over. */
    fun makeSourceFile(name: String, bytes: Int = 16): File {
        val directory = File(root, "sources/${UUID.randomUUID()}")
        directory.mkdirs()
        return File(directory, name).also { it.writeBytes(ByteArray(bytes) { 0x41 }) }
    }

    /** Commits one batch with identical 16-byte items and returns `ready/<batch-id>`. */
    fun commitBatch(
        names: List<String>,
        createdAt: Instant = Instant.now(),
        action: ShareAction = ShareAction.CLIPBOARD,
        intent: BatchIntent? = null,
    ): File {
        val staging = BatchStaging.create(inbox)
        val items = names.mapIndexed { index, name ->
            val itemId = UUID.randomUUID()
            makeSourceFile(name).copyTo(staging.destination(itemId, name))
            ManifestItem(
                id = itemId,
                displayName = name,
                relativePath = staging.relativePath(itemId, name),
                contentType = "public.zip-archive",
                byteCount = 16,
                itemIndex = 0,
                attachmentIndex = index,
                loadStrategy = LoadStrategy.FILE_REPRESENTATION,
            )
        }
        return staging.commit(
            manifest = BatchManifest(staging.batchId, createdAt, items, action),
            diagnostics = null,
            intent = intent,
            inbox = inbox,
        )
    }

    fun batchId(directory: File): UUID = UUID.fromString(directory.name)

    companion object {
        /** Deepest first: touching a directory after its children would reset it. */
        fun setModificationTime(time: Instant, tree: File) {
            tree.walkTopDown().toList()
                .sortedByDescending { it.toPath().nameCount }
                .forEach { Files.setLastModifiedTime(it.toPath(), FileTime.from(time)) }
        }
    }
}

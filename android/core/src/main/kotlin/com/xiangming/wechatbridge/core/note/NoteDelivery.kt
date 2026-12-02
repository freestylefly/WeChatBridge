package com.xiangming.wechatbridge.core.note

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.util.DisplayName
import com.xiangming.wechatbridge.core.util.Text
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Clock
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/** Why a delivery failed; :app maps each reason to its own wording. */
class NoteDeliveryException(val reason: Reason, cause: Throwable? = null) : Exception(reason.name, cause) {
    enum class Reason {
        /** No vault / folder picked yet (raised by callers that have no [TreeWriter]). */
        NOT_CONFIGURED,

        /** Nothing to deliver, or the archive copy produced no file. */
        UNREADABLE_ARCHIVE,

        /** The picked folder is gone, not a directory, or no longer writable. */
        INVALID_FOLDER,

        /** A source is not a regular file (a directory or a link). */
        INVALID_SOURCE,

        /** Rolling back a failed save left some of its files behind; [cause] is the original failure. */
        CLEANUP_FAILED,
    }
}

/**
 * Writes WeChat archives into a picked folder tree as Markdown plus a durable
 * copy of the original ZIP. Port of `KnowledgeDelivery` and
 * `FolderDelivery.save` (macos/Sources/WeChatBridgeCore).
 *
 * 「沉淀到 Obsidian」 (the tree is the vault) and 「沉淀到文件夹」 (the tree is
 * the picked folder) land the same shape: `<subfolder or 微信流>/聊天名的聊天.md`
 * plus `附件/` holding the original archive and the media unpacked from it.
 * A second delivery of the same chat merges into the note it wrote before.
 */
object NoteDelivery {
    const val DEFAULT_FOLDER = "微信流"
    const val ATTACHMENTS = "附件"

    private const val CHUNK = 1_048_576

    /**
     * Delivers [sources] (WeChat ZIPs from the inbox) into [tree]. [chatName]
     * is the chat's name as the app knows it (Android has no OCR); without it
     * the title falls back to the transcript's participants. Returns the
     * tree-relative path of each note written, merged or already up to date,
     * one per source.
     *
     * Throws [NoteDeliveryException] or the [IOException] of a failed write.
     */
    @Throws(NoteDeliveryException::class, IOException::class)
    fun deliver(
        sources: List<File>,
        tree: TreeWriter,
        subfolder: String,
        chatName: String?,
        sceneName: String?,
        clock: Clock = Clock.systemDefaultZone(),
        zone: ZoneId = ZoneId.systemDefault(),
        scratch: File? = null,
    ): List<String> {
        if (!tree.isWritableRoot()) throw NoteDeliveryException(NoteDeliveryException.Reason.INVALID_FOLDER)
        val subfolderPath = DisplayName.subfolderPath(subfolder)
        val folder = subfolderPath.ifEmpty { DEFAULT_FOLDER }
        return write(sources, tree, folder, chatName, sceneName, clock, zone, scratch)
    }

    private fun write(
        sources: List<File>,
        tree: TreeWriter,
        root: String,
        chatName: String?,
        sceneName: String?,
        clock: Clock,
        zone: ZoneId,
        scratch: File?,
    ): List<String> {
        if (sources.isEmpty()) throw NoteDeliveryException(NoteDeliveryException.Reason.UNREADABLE_ARCHIVE)
        val attachments = TreeWriter.join(root, ATTACHMENTS)
        tree.createDirectories(root)
        tree.createDirectory(attachments)

        val written = mutableListOf<String>()
        for (source in sources) {
            requireReadable(source)
            val transcript = readTranscript(source, zone)
            val archive = save(listOf(source), tree, attachments).firstOrNull()
                ?: throw NoteDeliveryException(NoteDeliveryException.Reason.UNREADABLE_ARCHIVE)
            val archiveName = Text.lastPathComponent(archive)
            val media = extractMedia(source, transcript, tree, attachments, scratch)

            val title = ObsidianNote.title(chatName, transcript, source.name)
            val markdown = ObsidianNote.render(
                title = title,
                chatName = chatName,
                sceneName = sceneName,
                createdAt = clock.instant(),
                transcript = transcript,
                archiveName = archiveName,
                attachments = media,
                zone = zone,
            )
            val noteName = DisplayName.sanitize(title) + ".md"
            val preferred = TreeWriter.join(root, noteName)
            if (transcript != null) {
                val existing = tree.readText(preferred)
                if (existing != null) {
                    when (
                        val outcome = ObsidianNote.merge(
                            existingMarkdown = existing,
                            transcript = transcript,
                            attachments = media,
                            archiveName = archiveName,
                            chatName = chatName,
                            sceneName = sceneName,
                            mergedAt = clock.instant(),
                            zone = zone,
                        )
                    ) {
                        is ObsidianNote.MergeOutcome.Merged -> {
                            tree.replaceText(preferred, outcome.markdown)
                            written += preferred
                            continue
                        }
                        ObsidianNote.MergeOutcome.NothingNew -> {
                            written += preferred
                            continue
                        }
                        ObsidianNote.MergeOutcome.NotApplicable -> Unit
                    }
                }
            }
            val bytes = markdown.toByteArray(Charsets.UTF_8)
            val note = tree.createUnique(root, noteName, ::numberedNote) { it.write(bytes) }
            written += note.path
        }
        return written
    }

    /**
     * Copies [sources] into directory [folder] of [tree] under their sanitized
     * names, numbering `name (2).ext` on collision; never replaces an existing
     * entry. On cancellation or failure every file this call created is removed
     * again (an output another writer replaced is left alone), so the call is
     * all-or-nothing. Sources are never modified. Port of `FolderDelivery.save`.
     */
    @Throws(NoteDeliveryException::class, IOException::class)
    fun save(
        sources: List<File>,
        tree: TreeWriter,
        folder: String,
        checkCancellation: () -> Unit = {},
    ): List<String> {
        checkCancellation()
        if (!tree.isWritableRoot() || !tree.isDirectory(folder)) {
            throw NoteDeliveryException(NoteDeliveryException.Reason.INVALID_FOLDER)
        }
        if (sources.isEmpty()) return emptyList()
        val prepared = sources.map { source ->
            checkCancellation()
            requireRegular(source.toPath())
            source.toPath() to savedName(source.name)
        }

        val published = mutableListOf<TreeWriter.Created>()
        try {
            for ((path, name) in prepared) {
                checkCancellation()
                published += tree.createUnique(folder, name, ::numberedCopy) { output ->
                    copy(path, output, checkCancellation)
                }
            }
            checkCancellation()
            return published.map { it.path }
        } catch (error: Throwable) {
            var cleanupFailed = false
            for (file in published.asReversed()) {
                try {
                    tree.remove(file)
                } catch (_: IOException) {
                    cleanupFailed = true
                }
            }
            if (cleanupFailed) throw NoteDeliveryException(NoteDeliveryException.Reason.CLEANUP_FAILED, error)
            throw error
        }
    }

    /** `DisplayName.sanitize`, then room for a collision suffix even with a long extension. */
    internal fun savedName(raw: String): String {
        val name = DisplayName.sanitize(raw)
        if (Text.utf8Length(name) <= 200) return name
        val clusters = Text.graphemes(name).toMutableList()
        var bytes = Text.utf8Length(name)
        while (bytes > 200 && clusters.isNotEmpty()) bytes -= Text.utf8Length(clusters.removeAt(clusters.lastIndex))
        return clusters.joinToString("")
    }

    /** `name (2).ext`, as `FolderDelivery.uniqueName`. */
    internal fun numberedCopy(name: String, number: Int): String {
        if (number <= 1) return name
        val ext = Text.pathExtension(name)
        return Text.deletingPathExtension(name) + " ($number)" + if (ext.isEmpty()) "" else ".$ext"
    }

    /** `聊天名 2.md`, as `KnowledgeDelivery.uniqueURL`. */
    internal fun numberedNote(name: String, number: Int): String {
        val suffix = if (number == 1) "" else " $number"
        return Text.deletingPathExtension(name) + suffix + "." + Text.pathExtension(name)
    }

    private fun readTranscript(source: File, zone: ZoneId): WeChatArchive.Transcript? = try {
        WeChatArchive.transcript(source, zone)
    } catch (_: WeChatReadException) {
        null
    } catch (_: IOException) {
        null
    }

    /**
     * The media the archive carries, saved into [attachments]; maps each name
     * as the TXT mentions it to the name it was saved under. Best effort: any
     * failure leaves no media (save rolls back its own files) and an empty map.
     */
    private fun extractMedia(
        source: File,
        transcript: WeChatArchive.Transcript?,
        tree: TreeWriter,
        attachments: String,
        scratch: File?,
    ): Map<String, String> {
        if (transcript == null) return emptyMap()
        var staging: Path? = null
        return try {
            staging = if (scratch != null) {
                Files.createDirectories(scratch.toPath())
                Files.createTempDirectory(scratch.toPath(), "wechatbridge-media-")
            } else {
                Files.createTempDirectory("wechatbridge-media-")
            }
            val names = WeChatArchive.extract(source, staging.toFile()).filter { it != transcript.path }
            val files = names.map { staging.resolve(it).toFile() }
            val saved = save(files, tree, attachments)
            val result = LinkedHashMap<String, String>()
            for ((file, destination) in files.zip(saved)) result[file.name] = Text.lastPathComponent(destination)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        } finally {
            staging?.let { deleteTree(it) }
        }
    }

    private fun requireReadable(source: File) {
        // Swift reads the whole archive first; a missing source fails here.
        Files.newByteChannel(source.toPath(), StandardOpenOption.READ).close()
    }

    private fun requireRegular(path: Path) {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attributes.isRegularFile) throw NoteDeliveryException(NoteDeliveryException.Reason.INVALID_SOURCE)
    }

    private fun copy(source: Path, output: java.io.OutputStream, checkCancellation: () -> Unit) {
        Files.newByteChannel(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val buffer = java.nio.ByteBuffer.allocate(CHUNK)
            while (true) {
                checkCancellation()
                buffer.clear()
                val count = channel.read(buffer)
                if (count <= 0) break
                checkCancellation()
                output.write(buffer.array(), 0, count)
            }
        }
        checkCancellation()
    }

    /** Removes a private staging tree without following links. */
    private fun deleteTree(root: Path) {
        try {
            Files.walk(root).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
        } catch (_: IOException) {
            // Temporary files only; the OS cleans them eventually.
        }
    }
}

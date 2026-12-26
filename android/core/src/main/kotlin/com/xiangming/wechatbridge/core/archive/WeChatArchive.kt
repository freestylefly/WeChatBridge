package com.xiangming.wechatbridge.core.archive

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId

/**
 * Reads WeChat's own "聊天记录_<date>_<time>.zip" export without extracting
 * paths blindly or calling an external tool. Port of `WeChatNativeArchive`.
 *
 * Every function takes an [ArchiveSource]; use [ArchiveSource.open] for files
 * (streamed, never fully loaded) and [ArchiveSource.of] in tests.
 */
object WeChatArchive {
    data class Transcript(
        val path: String,
        val body: String,
        /** Null when the TXT is not in a recognizable WeChat format. */
        val records: List<TranscriptRecord>?,
    ) {
        val start: Instant? get() = records?.minOfOrNull { it.date }
        val end: Instant? get() = records?.maxOfOrNull { it.date }
    }

    private const val NATIVE_TRANSCRIPT = "聊天记录.txt"

    /**
     * Picks the transcript: the entry named `聊天记录.txt` if present,
     * otherwise the `.txt` (≤ 16 MiB) with the most parsed records.
     * Returns null when the archive has no readable text.
     */
    fun transcript(
        source: ArchiveSource,
        zone: ZoneId = ZoneId.systemDefault(),
        checkCancellation: () -> Unit = {},
    ): Transcript? {
        val directory = ZipDirectory.read(source)
        val candidates = mutableListOf<Transcript>()
        for (entry in directory.entries) {
            if (!entry.isText()) continue
            checkCancellation()
            val bytes = ZipDirectory.readEntry(source, entry, collect = true, checkCancellation = checkCancellation)
            val text = ZipNameDecoder.decodeText(bytes, directory.nameEncoding) ?: continue
            candidates += Transcript(entry.name, text, TranscriptRecord.parseOrNull(text, zone))
        }
        candidates.firstOrNull { it.path.substringAfterLast('/') == NATIVE_TRANSCRIPT }?.let { return it }
        return candidates.maxByOrNull { it.records?.size ?: 0 }
    }

    fun transcript(file: File, zone: ZoneId = ZoneId.systemDefault(), checkCancellation: () -> Unit = {}): Transcript? =
        ArchiveSource.open(file).use { transcript(it, zone, checkCancellation) }

    /**
     * Extracts every entry into [destination], which must be an existing,
     * empty, private directory. All paths are validated before anything is
     * written; files are created with CREATE_NEW and never follow symlinks.
     * Returns the names of the extracted files (directories omitted).
     */
    fun extract(source: ArchiveSource, destination: File, checkCancellation: () -> Unit = {}): List<String> {
        val entries = ZipDirectory.read(source).entries
        val root = destination.toPath()
        val existing = destination.list() ?: throw WeChatReadException.invalid("destination missing")
        if (existing.isNotEmpty()) throw WeChatReadException.invalid("destination not empty")

        val seen = HashMap<String, String>()
        for (entry in entries) {
            checkCancellation()
            val path = if (entry.isDirectory) entry.name.dropLast(1) else entry.name
            val parts = path.split('/')
            val expectedType = if (entry.isDirectory) 0x4000 else 0x8000 // S_IFDIR / S_IFREG
            val valid = parts.isNotEmpty() &&
                parts.all { it.isNotEmpty() && it != "." && it != ".." } &&
                '\\' !in path && ':' !in path &&
                path.codePoints().noneMatch { Character.getType(it) == Character.CONTROL.toInt() } &&
                (entry.fileType == 0 || entry.fileType == expectedType)
            if (!valid) throw WeChatReadException.invalid("unsafe entry path")
            // Catch case / Unicode-normalization aliases, parents included.
            for (end in 1..parts.size) {
                val prefix = parts.subList(0, end).joinToString("/")
                val key = Normalizer.normalize(prefix, Normalizer.Form.NFC).lowercase()
                val prior = seen[key]
                if (prior != null && prior != prefix) throw WeChatReadException.invalid("aliased entry path")
                seen[key] = prefix
            }
        }

        for (entry in entries) {
            checkCancellation()
            val output = root.resolve(entry.name).normalize()
            if (!output.startsWith(root)) throw WeChatReadException.invalid("entry escapes destination")
            if (entry.isDirectory) {
                if (entry.expanded != 0L) throw WeChatReadException.invalid("directory with data")
                createDirectories(root, output)
            } else {
                createDirectories(root, output.parent)
                Files.newOutputStream(
                    output,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS,
                ).use { stream ->
                    ZipDirectory.readEntry(source, entry, collect = false, checkCancellation = checkCancellation) { buffer, count ->
                        stream.write(buffer, 0, count)
                    }
                }
            }
        }
        return entries.filterNot { it.isDirectory }.map { it.name }
    }

    fun extract(file: File, destination: File, checkCancellation: () -> Unit = {}): List<String> =
        ArchiveSource.open(file).use { extract(it, destination, checkCancellation) }

    /**
     * Verifies the whole archive (every entry's CRC) and estimates its message
     * count. Throws when the archive has no non-empty file. Returns null when
     * no TXT is recognizable (a future format or attachments only); with
     * several transcripts it returns the largest count rather than a sum.
     */
    fun messageCount(
        source: ArchiveSource,
        zone: ZoneId = ZoneId.systemDefault(),
        checkCancellation: () -> Unit = {},
    ): Int? {
        checkCancellation()
        val directory = ZipDirectory.read(source)
        if (directory.entries.none { !it.isDirectory && it.expanded > 0 }) throw WeChatReadException.invalid("no content")
        var count: Int? = null
        for (entry in directory.entries) {
            if (entry.isDirectory) continue
            checkCancellation()
            val isText = entry.isText()
            val bytes = ZipDirectory.readEntry(source, entry, collect = isText, checkCancellation = checkCancellation)
            if (!isText) continue
            val text = ZipNameDecoder.decodeText(bytes, directory.nameEncoding) ?: continue
            val records = TranscriptRecord.parseOrNull(text, zone) ?: continue
            count = maxOf(count ?: 0, records.size)
        }
        checkCancellation()
        return count
    }

    fun messageCount(file: File, zone: ZoneId = ZoneId.systemDefault(), checkCancellation: () -> Unit = {}): Int? =
        ArchiveSource.open(file).use { messageCount(it, zone, checkCancellation) }

    private fun ZipDirectory.Entry.isText(): Boolean =
        !isDirectory && name.lowercase().endsWith(".txt") && expanded <= ZipDirectory.MAX_COLLECTED

    /** Creates each missing directory below [root] without following links. */
    private fun createDirectories(root: Path, target: Path) {
        if (target == root) return
        var current = root
        for (part in root.relativize(target)) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) throw WeChatReadException.invalid("symlink in path")
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(current)
            else if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) throw WeChatReadException.invalid("file where directory expected")
        }
    }
}

package com.xiangming.wechatbridge.core.archive

import com.xiangming.wechatbridge.core.WeChatReadException
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * A strict, read-only ZIP reader for WeChat exports — a line-by-line port of
 * the private `directory` / `read` helpers in `WeChatNativeArchive.swift`.
 *
 * Fails closed on: multi-disk, ZIP64, encryption, methods other than
 * stored/deflate, more than 1000 entries, more than 1 GiB expanded, duplicate
 * names, entries pointing past the central directory, and any size or CRC
 * mismatch. Sizes come from the central directory, so data descriptors
 * (flag bit 3) need no special handling.
 */
internal class ZipDirectory private constructor(
    val entries: List<Entry>,
    /** GBK when any entry name needed the GBK fallback. */
    val nameEncoding: ZipNameDecoder.Encoding,
) {
    data class Entry(
        val name: String,
        val method: Int,
        val crc: Long,
        val compressed: Long,
        val expanded: Long,
        val offset: Long,
        /** `(externalAttributes >> 16) & 0o170000`; 0 when not set. */
        val fileType: Int,
    ) {
        val isDirectory: Boolean get() = name.endsWith("/")
    }

    companion object {
        const val MAX_ENTRIES = 1000
        const val MAX_TOTAL_EXPANDED = 1_073_741_824L
        const val MAX_COLLECTED = 16_777_216L
        private const val EOCD_SIZE = 22
        private const val MAX_COMMENT = 65_535
        private const val CHUNK = 65_536

        private const val SIG_EOCD = 0x06054b50L
        private const val SIG_CENTRAL = 0x02014b50L
        private const val SIG_LOCAL = 0x04034b50L

        fun read(source: ArchiveSource): ZipDirectory {
            val size = source.size
            if (size < EOCD_SIZE) throw WeChatReadException.invalid("too small")

            // The EOCD must sit exactly `22 + commentLength` bytes from the end.
            val tailLength = minOf(size, (EOCD_SIZE + MAX_COMMENT).toLong()).toInt()
            val tailStart = size - tailLength
            val tail = ByteArray(tailLength).also { source.readFully(tailStart, it) }
            var endInTail = -1
            for (i in tailLength - EOCD_SIZE downTo 0) {
                if (u32(tail, i) == SIG_EOCD && i + EOCD_SIZE + u16(tail, i + 20) == tailLength) {
                    endInTail = i; break
                }
            }
            if (endInTail < 0) throw WeChatReadException.invalid("no end of central directory")
            val end = tailStart + endInTail
            if (u16(tail, endInTail + 4) != 0 || u16(tail, endInTail + 6) != 0) throw WeChatReadException.invalid("multi-disk")
            val count = u16(tail, endInTail + 10)
            val cdSize = u32(tail, endInTail + 12)
            val cdStart = u32(tail, endInTail + 16)
            if (count !in 1..MAX_ENTRIES || u16(tail, endInTail + 8) != count || cdStart + cdSize != end) {
                throw WeChatReadException.invalid("bad central directory bounds")
            }
            // Bounded: at most 1000 headers, each at most 46 + 3 × 65535 bytes.
            val cd = ByteArray(cdSize.toInt()).also { source.readFully(cdStart, it) }

            val entries = ArrayList<Entry>(count)
            val seen = HashSet<String>()
            var usedGbk = false
            var total = 0L
            var cursor = 0
            repeat(count) {
                if (cursor + 46 > cd.size || u32(cd, cursor) != SIG_CENTRAL) throw WeChatReadException.invalid("bad central header")
                val flags = u16(cd, cursor + 8)
                val method = u16(cd, cursor + 10)
                val nameLength = u16(cd, cursor + 28)
                val extra = u16(cd, cursor + 30)
                val comment = u16(cd, cursor + 32)
                val headerEnd = cursor + 46 + nameLength + extra + comment
                if (flags and 1 != 0 || method !in setOf(0, 8) || u16(cd, cursor + 34) != 0 || headerEnd > cd.size) {
                    throw WeChatReadException.invalid("unsupported entry")
                }
                val rawName = cd.copyOfRange(cursor + 46, cursor + 46 + nameLength)
                val decoded = ZipNameDecoder.decode(rawName, utf8Flag = flags and 0x800 != 0)
                    ?: throw WeChatReadException.invalid("undecodable entry name")
                if (decoded.encoding == ZipNameDecoder.Encoding.GBK) usedGbk = true
                val name = decoded.name
                if (name.isEmpty() || !seen.add(name)) throw WeChatReadException.invalid("empty or duplicate name")
                val entry = Entry(
                    name = name,
                    method = method,
                    crc = u32(cd, cursor + 16),
                    compressed = u32(cd, cursor + 20),
                    expanded = u32(cd, cursor + 24),
                    offset = u32(cd, cursor + 42),
                    fileType = ((u32(cd, cursor + 38) shr 16) and 0xF000L).toInt(),
                )
                total += entry.expanded
                if (total > MAX_TOTAL_EXPANDED || entry.offset >= cdStart) throw WeChatReadException.invalid("too large or bad offset")
                entries += entry
                cursor = headerEnd
            }
            if (cursor != cd.size) throw WeChatReadException.invalid("trailing central directory bytes")
            return ZipDirectory(entries, if (usedGbk) ZipNameDecoder.Encoding.GBK else ZipNameDecoder.Encoding.UTF8)
        }

        /**
         * Streams one entry, verifying the local header, the exact expanded
         * size and the CRC. Returns the bytes when `collect` is true (only
         * allowed for entries ≤ 16 MiB), otherwise an empty array.
         */
        fun readEntry(
            source: ArchiveSource,
            entry: Entry,
            collect: Boolean,
            checkCancellation: () -> Unit = {},
            write: ((ByteArray, Int) -> Unit)? = null,
        ): ByteArray {
            if (collect && entry.expanded > MAX_COLLECTED) throw WeChatReadException.invalid("entry too large to collect")
            val local = ByteArray(30)
            source.readFully(entry.offset, local)
            if (u32(local, 0) != SIG_LOCAL || u16(local, 8) != entry.method) throw WeChatReadException.invalid("bad local header")
            val start = entry.offset + 30 + u16(local, 26) + u16(local, 28)
            if (start > source.size || entry.compressed > source.size - start) throw WeChatReadException.invalid("entry past end")

            val result = if (collect) java.io.ByteArrayOutputStream(entry.expanded.toInt()) else null
            val crc = CRC32()
            var expanded = 0L

            fun emit(buffer: ByteArray, count: Int) {
                if (count == 0) return
                crc.update(buffer, 0, count)
                result?.write(buffer, 0, count)
                write?.invoke(buffer, count)
            }

            if (entry.method == 0) {
                if (entry.expanded != entry.compressed) throw WeChatReadException.invalid("stored size mismatch")
                val buffer = ByteArray(CHUNK)
                var offset = 0L
                while (offset < entry.compressed) {
                    checkCancellation()
                    val count = minOf(CHUNK.toLong(), entry.compressed - offset).toInt()
                    source.readFully(start + offset, buffer, 0, count)
                    emit(buffer, count)
                    offset += count
                }
                expanded = entry.compressed
            } else {
                val inflater = Inflater(true)
                try {
                    val input = ByteArray(CHUNK)
                    val output = ByteArray(CHUNK)
                    var fed = 0L
                    while (!inflater.finished()) {
                        checkCancellation()
                        if (inflater.needsInput()) {
                            if (fed == entry.compressed) throw WeChatReadException.invalid("deflate stream truncated")
                            val count = minOf(CHUNK.toLong(), entry.compressed - fed).toInt()
                            source.readFully(start + fed, input, 0, count)
                            inflater.setInput(input, 0, count)
                            fed += count
                        }
                        val produced = try {
                            inflater.inflate(output)
                        } catch (e: DataFormatException) {
                            throw WeChatReadException.invalid("corrupt deflate stream", e)
                        }
                        if (produced == 0 && !inflater.finished() && !inflater.needsInput()) {
                            throw WeChatReadException.invalid("deflate stream stalled")
                        }
                        expanded += produced
                        if (expanded > entry.expanded) throw WeChatReadException.invalid("expanded past declared size")
                        emit(output, produced)
                    }
                    // The compressed bytes must be consumed exactly.
                    if (inflater.remaining != 0 || fed != entry.compressed) throw WeChatReadException.invalid("trailing compressed bytes")
                } finally {
                    inflater.end()
                }
            }
            if (expanded != entry.expanded || crc.value != entry.crc) throw WeChatReadException.invalid("size or CRC mismatch")
            return result?.toByteArray() ?: ByteArray(0)
        }

        private fun u16(b: ByteArray, at: Int): Int {
            if (at < 0 || at + 2 > b.size) throw WeChatReadException.invalid("short read")
            return (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        }

        private fun u32(b: ByteArray, at: Int): Long {
            if (at < 0 || at + 4 > b.size) throw WeChatReadException.invalid("short read")
            return (b[at].toLong() and 0xFF) or
                ((b[at + 1].toLong() and 0xFF) shl 8) or
                ((b[at + 2].toLong() and 0xFF) shl 16) or
                ((b[at + 3].toLong() and 0xFF) shl 24)
        }
    }
}

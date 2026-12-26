package com.xiangming.wechatbridge.core.archive

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WeChatArchiveTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    // ---- Ported from macos/Tests/WeChatBridgeCoreTests/WeChatNativeArchiveTests.swift ----

    /** Python zipfile, stored: multiline messages, media reference, UTF-8 names, attachment CRC. */
    private val storedZip = "UEsDBBQAAAgAAMBAJV0fGRySiQAAAIkAAAAQAAAA6IGK5aSp6K6w5b2VLnR4dMK355SyCjIwMjblubQ55pyINeaXpSAwODowNQrkvaDlpb0K56ys5LqM6KGMCgrCt+S5mQoyMDI25bm0OeaciDXml6UgMDg6MDUK5L2g5aW9CuesrOS6jOihjAoKwrfnlLIKMjAyNuW5tDnmnIg15pelIDA4OjA2CmltYWdlcy9waG90by5wbmcKUEsDBBQAAAAAAMBAJV2KfiaRIAAAACAAAAAQAAAAaW1hZ2VzL3Bob3RvLnBuZwABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4fUEsBAhQDFAAACAAAwEAlXR8ZHJKJAAAAiQAAABAAAAAAAAAAAAAAAIABAAAAAOiBiuWkqeiusOW9lS50eHRQSwECFAMUAAAAAADAQCVdin4mkSAAAAAgAAAAEAAAAAAAAAAAAAAAgAG3AAAAaW1hZ2VzL3Bob3RvLnBuZ1BLBQYAAAAAAgACAHwAAAAFAQAAAAA="

    @Test
    fun nativeArchiveStoredWithMedia() {
        assertEquals(3, WeChatArchive.messageCount(source(storedZip)))
    }

    @Test
    fun rejectsEmptyFilesAndArchives() {
        val fixtures = listOf(
            ByteArray(0),
            Base64.getDecoder().decode("UEsFBgAAAAAAAAAAAAAAAAAAAAAAAA=="),
            Base64.getDecoder().decode("UEsDBBQAAAAIAAAAJ10AAAAAAgAAAAAAAAAOAAAAdHJhbnNjcmlwdC50eHQDAFBLAQIUAxQAAAAIAAAAJ10AAAAAAgAAAAAAAAAOAAAAAAAAAAAAAACAAQAAAAB0cmFuc2NyaXB0LnR4dFBLBQYAAAAAAQABADwAAAAuAAAAAAA="),
        )
        for (bytes in fixtures) {
            val error = assertThrows(WeChatReadException::class.java) { WeChatArchive.messageCount(ArchiveSource.of(bytes)) }
            assertEquals(WeChatReadException.Kind.INVALID_TRANSCRIPT, error.kind)
        }
    }

    @Test
    fun transcriptParserKeepsMultilineBodiesAndRejectsUnrecognizedHeaders() {
        val body = "·甲\n2026年9月5日 08:05\n第一行\n第二行\n\n·甲\n2026年9月5日 08:06\n再见\n"
        assertEquals(listOf("第一行\n第二行", "再见"), TranscriptRecord.parse(body).map { it.text })
        assertThrows(WeChatReadException::class.java) { TranscriptRecord.parse("unrecognized text") }
    }

    // ---- Transcript details ----

    @Test
    fun transcriptHandlesCrlfBomTimezoneAndImpossibleDates() {
        val rows = TranscriptRecord.parse("﻿·甲\r\n2026年10月20日 09:00\r\n  你好　\r\n", shanghai)
        assertEquals(1, rows.size)
        assertEquals("甲", rows[0].sender)
        assertEquals("你好", rows[0].text)
        assertEquals(Instant.parse("2026-10-20T01:00:00Z"), rows[0].date)
        assertThrows(WeChatReadException::class.java) { TranscriptRecord.parse("·甲\n2026年2月30日 09:00\nx\n") }
    }

    // ---- Shared iOS fixtures (ios/Tests/Fixtures, written by ios/Scripts/make-fixtures.py) ----

    @Test
    fun groupAFixtureParsesAllPlaceholderKinds() {
        val file = fixture("group-a.zip")
        val transcript = WeChatArchive.transcript(file, shanghai)!!
        assertEquals("聊天记录.txt", transcript.path)
        val records = transcript.records!!
        assertEquals(8, records.size)
        assertEquals(setOf("甲", "乙", "丙"), records.map { it.sender }.toSet())
        assertEquals("早上好，今天讨论发布计划", records.first().text)
        assertEquals("第一行\n第二行", records[6].text)
        assertEquals(Instant.parse("2026-10-20T01:00:00Z"), transcript.start)
        assertEquals(Instant.parse("2026-10-20T01:07:00Z"), transcript.end)
        assertEquals(8, WeChatArchive.messageCount(file, shanghai))
    }

    @Test
    fun groupAFixtureExtractsMediaByteForByte(@TempDir dir: File) {
        val names = WeChatArchive.extract(fixture("group-a.zip"), dir)
        val media = "聊天记录内的图片、视频和文件/"
        assertEquals(
            setOf("聊天记录.txt", "${media}微信图片_20261020_1.png", "${media}录屏_1.mp4", "${media}需求文档.pdf"),
            names.toSet(),
        )
        assertArrayEquals("%PDF-1.4\n%%EOF\n".toByteArray(), File(dir, "${media}需求文档.pdf").readBytes())
        assertEquals(0x89.toByte(), File(dir, "${media}微信图片_20261020_1.png").readBytes()[0])
    }

    @Test
    fun otherFixturesMatchSwiftSemantics() {
        val notWeChat = WeChatArchive.transcript(fixture("not-wechat.zip"))!!
        assertEquals("readme.txt", notWeChat.path)
        assertNull(notWeChat.records)
        assertNull(WeChatArchive.messageCount(fixture("not-wechat.zip")))

        assertNull(WeChatArchive.transcript(fixture("files-only.zip")))
        assertNull(WeChatArchive.messageCount(fixture("files-only.zip")))

        assertEquals(2, WeChatArchive.messageCount(fixture("interleave.zip")))
        assertEquals(3, WeChatArchive.messageCount(fixture("group-a-later.zip")))
        assertNotNull(WeChatArchive.transcript(fixture("text-note.zip")))
    }

    // ---- Android-specific encodings ----

    private val sample = "·甲\n2026年10月20日 09:00\n你好\n\n·乙\n2026年10月20日 09:01\n[图片] 微信图片_1.png\n"

    @Test
    fun gbkNamesWithoutFlagFallBackToGbk(@TempDir dir: File) {
        val gbk = Charset.forName("GBK")
        val bytes = zip(gbk, "聊天记录.txt" to sample.toByteArray(), "聊天记录内的图片、视频和文件/微信图片_1.png" to byteArrayOf(1, 2, 3))
        val transcript = WeChatArchive.transcript(ArchiveSource.of(bytes))!!
        assertEquals("聊天记录.txt", transcript.path)
        assertEquals(2, transcript.records!!.size)
        val names = WeChatArchive.extract(ArchiveSource.of(bytes), dir)
        assertTrue("聊天记录内的图片、视频和文件/微信图片_1.png" in names)
    }

    @Test
    fun gbkTranscriptBodyIsReadWhenNamesAreGbk() {
        val gbk = Charset.forName("GBK")
        val bytes = zip(gbk, "聊天记录.txt" to sample.toByteArray(gbk))
        assertEquals(2, WeChatArchive.messageCount(ArchiveSource.of(bytes)))
    }

    @Test
    fun utf8FlagAndDataDescriptorsAreAccepted() {
        // ZipOutputStream sets bit 11 for non-ASCII UTF-8 names and writes
        // deflated entries with data descriptors (bit 3).
        val bytes = zip(Charsets.UTF_8, "聊天记录.txt" to sample.toByteArray())
        assertTrue(u16(bytes, 6) and 0x0808 == 0x0808, "fixture should carry both flags")
        assertEquals(2, WeChatArchive.messageCount(ArchiveSource.of(bytes)))
    }

    @Test
    fun utf8FlagWithInvalidUtf8NameIsRejected() {
        val gbk = Charset.forName("GBK")
        val bytes = zip(gbk, "聊天记录.txt" to sample.toByteArray())
        // Claim UTF-8 in the central header while the bytes are GBK.
        val central = indexOf(bytes, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        setU16(bytes, central + 8, u16(bytes, central + 8) or 0x800)
        assertThrows(WeChatReadException::class.java) { WeChatArchive.transcript(ArchiveSource.of(bytes)) }
    }

    // ---- Fail-closed checks ----

    @Test
    fun corruptedDataFailsCrc() {
        val bytes = storedZipBytes()
        // First stored entry data starts after the 30-byte local header + 16-byte name.
        bytes[30 + 16 + 3] = (bytes[30 + 16 + 3] + 1).toByte()
        assertThrows(WeChatReadException::class.java) { WeChatArchive.messageCount(ArchiveSource.of(bytes)) }
    }

    @Test
    fun encryptedEntriesAreRejected() {
        val bytes = storedZipBytes()
        val central = indexOf(bytes, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
        setU16(bytes, central + 8, u16(bytes, central + 8) or 1)
        assertThrows(WeChatReadException::class.java) { WeChatArchive.messageCount(ArchiveSource.of(bytes)) }
    }

    @Test
    fun traversalAndAliasesAreRejectedBeforeWriting(@TempDir dir: File) {
        for (names in listOf(listOf("../evil.txt"), listOf("a/./b.txt"), listOf("a\\b.txt"), listOf("A/x.txt", "a/y.txt"))) {
            val target = File(dir, "out-${names.hashCode()}").apply { mkdirs() }
            val bytes = zip(Charsets.UTF_8, *names.map { it to "x".toByteArray() }.toTypedArray())
            assertThrows(WeChatReadException::class.java) { WeChatArchive.extract(ArchiveSource.of(bytes), target) }
            assertEquals(0, target.list()!!.size, "nothing may be written for $names")
        }
    }

    @Test
    fun extractRequiresEmptyDestination(@TempDir dir: File) {
        File(dir, "existing").writeText("x")
        assertThrows(WeChatReadException::class.java) { WeChatArchive.extract(ArchiveSource.of(storedZipBytes()), dir) }
    }

    @Test
    fun cancellationPropagates() {
        class Cancelled : RuntimeException()
        assertThrows(Cancelled::class.java) {
            WeChatArchive.messageCount(ArchiveSource.of(storedZipBytes())) { throw Cancelled() }
        }
    }

    @Test
    fun fileSourceMatchesByteSource(@TempDir dir: File) {
        val file = File(dir, "stored.zip").apply { writeBytes(storedZipBytes()) }
        assertEquals(3, WeChatArchive.messageCount(file, ZoneOffset.UTC))
    }

    // ---- Helpers ----

    private fun storedZipBytes() = Base64.getDecoder().decode(storedZip)
    private fun source(base64: String) = ArchiveSource.of(Base64.getDecoder().decode(base64))

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    private fun zip(charset: Charset, vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, charset).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun setU16(b: ByteArray, at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
    private fun indexOf(b: ByteArray, needle: ByteArray): Int =
        (0..b.size - needle.size).first { i -> needle.indices.all { b[i + it] == needle[it] } }
}

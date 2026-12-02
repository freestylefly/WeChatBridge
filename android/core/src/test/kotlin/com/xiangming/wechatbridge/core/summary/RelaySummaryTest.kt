package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.note.ObsidianNote

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

class RelaySummaryTest {
    private lateinit var fixtures: FixtureBatches

    @BeforeEach
    fun setUp() {
        fixtures = FixtureBatches()
    }

    @AfterEach
    fun tearDown() {
        fixtures.tearDown()
    }

    // ---- Ported from ios/Tests/RelaySummaryTests.swift ----

    @Test
    fun testGroupSummary() {
        val batch = fixtures.batch("group-a.zip")
        try {
            val summary = RelaySummary.make(batch)
            assertFalse(summary.parseFailed)
            assertEquals(8, summary.messageCount)
            assertEquals(listOf("甲", "乙", "丙"), summary.senders)
            assertEquals(3, summary.mediaCount)
            assertEquals(2, summary.preview.size)
            assertEquals("甲：早上好，今天讨论发布计划", summary.preview[0])
            assertNotNull(summary.start)
            assertNotNull(summary.end)
            assertEquals(7 * 60L, Duration.between(summary.start, summary.end).seconds)
            assertEquals(batch.items[0].id, summary.archiveItemId)
            // The last message is a sticker; search needs the last typed words.
            assertEquals("第一行", summary.anchor)
            assertEquals("甲", summary.last?.sender)
            assertFalse(summary.hitsForwardLimit)
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    @Test
    fun testZipWithoutTextIsParseFailed() {
        val batch = fixtures.batch("files-only.zip")
        try {
            val summary = RelaySummary.make(batch)
            assertEquals(RelaySummary.Kind.FILES, summary.kind)
            assertTrue(summary.parseFailed)
            assertNull(summary.messageCount)
            assertEquals("files-only.zip", summary.title)
            assertEquals("1 个附件", summary.counts.format())
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    /**
     * A single exported message: `·` heading, then lines, but no timestamps.
     */
    @Test
    fun testTextInAnotherLayoutIsReadAsText() {
        val batch = fixtures.batch("text-note.zip")
        try {
            val summary = RelaySummary.make(batch)
            assertEquals(RelaySummary.Kind.TEXT, summary.kind)
            assertFalse(summary.parseFailed)
            assertEquals("示例收藏 - 资料合集 第一期 10月23日更新", summary.title)
            assertEquals(listOf("公开课讲义合集", "https://example.com/s/a1"), summary.preview)
            assertNull(summary.messageCount)
            assertEquals(0, summary.mediaCount)
            assertEquals("文本", summary.counts.format())

            val loadedResult = LoadedTranscript.load(batch)
            assertNotNull(loadedResult)
            val loaded = loadedResult!!.getOrThrow()
            assertTrue(loaded.records.isEmpty())
            assertTrue(loaded.text?.startsWith("·示例收藏") == true)
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    @Test
    fun testChatExportWinsOverPlainText() {
        val batch = fixtures.batch("text-note.zip", "group-a.zip")
        try {
            val summary = RelaySummary.make(batch)
            assertEquals(RelaySummary.Kind.CHAT, summary.kind)
            assertEquals(batch.items[1].id, summary.archiveItemId)
            assertEquals("8 条消息 · 4 个附件", summary.counts.format())
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    @Test
    fun testPlainTextLinksAreLive() {
        val links = PlainLinks.extract("工具清单\nhttps://example.com/s/c3")
        assertEquals(listOf("https://example.com/s/c3"), links)
    }

    @Test
    fun testCacheRoundTrip() {
        val batch = fixtures.batch("interleave.zip")
        try {
            val summary = RelaySummary.make(batch)
            summary.store(batch.directory)
            assertEquals(summary, RelaySummary.cached(batch.directory))
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    @Test
    fun testExtractionIsReused() {
        val batch = fixtures.batch("group-a.zip")
        try {
            val file = batch.items[0].file
            val first = RelayFiles.extract(file, batch.id)
            val second = RelayFiles.extract(file, batch.id)
            assertEquals(first.names, second.names)
            assertTrue(File(first.directory, "聊天记录.txt").exists())
        } finally {
            RelayFiles.remove(batch.id)
        }
    }

    @Test
    fun testRangeFormatting() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDateTime.of(2026, 10, 20, 9, 0).atZone(zone).toInstant()
        assertEquals("10月20日 09:00–09:07", RelayFormat.range(start, start.plusSeconds(420), zoneId = zone))
        assertEquals("10月20日 09:00–10月21日 09:00", RelayFormat.range(start, start.plusSeconds(86400), zoneId = zone))
        assertNull(RelayFormat.range(null, null))
    }

    @Test
    fun testTextCardShowsOneLinkAsItsDomain() {
        val summary = RelaySummary.make(
            text = "合集\n讲义\nhttps://example.com/s/a1",
            archiveName = "a.txt",
            mediaCount = 0,
            archiveItemId = null
        )
        assertEquals(listOf("讲义", "🔗 example.com"), RelaySummary.previewLines(summary))

        val twoLinks = RelaySummary.make(
            text = "合集\nhttps://example.com/1\nhttps://example.org/2",
            archiveName = "a.txt",
            mediaCount = 0,
            archiveItemId = null
        )
        assertEquals(listOf("🔗 example.com"), RelaySummary.previewLines(twoLinks))
    }

    // ---- Additional Kotlin / Android :core test cases ----

    @Test
    fun appCacheToCustomPath(@TempDir tempDir: File) {
        val batchId = UUID.randomUUID()
        val summary = RelaySummary(
            title = "自定义缓存测试",
            messageCount = 42,
            senders = listOf("Alice", "Bob"),
            start = Instant.parse("2026-10-20T01:00:00Z"),
            end = Instant.parse("2026-10-20T01:30:00Z"),
            preview = listOf("Alice：你好", "Bob：收到"),
            mediaCount = 2,
            kind = RelaySummary.Kind.CHAT,
            source = ShareSource.WECHAT,
            archiveItemId = UUID.randomUUID(),
        )

        val targetFile = File(tempDir, "summaries/$batchId.json")
        summary.writeTo(targetFile)

        assertTrue(targetFile.exists())
        val loaded = RelaySummary.loadFrom(targetFile)
        assertEquals(summary, loaded)
    }

    @Test
    fun jsonSerializationMatchesSwiftCodableSchema() {
        val itemId = UUID.fromString("12345678-1234-1234-1234-1234567890AB")
        val summary = RelaySummary(
            schemaVersion = 4,
            title = "JSON格式校验",
            messageCount = 10,
            senders = listOf("User1"),
            start = Instant.parse("2026-10-20T01:00:00Z"),
            end = Instant.parse("2026-10-20T01:05:00Z"),
            preview = listOf("User1：测试"),
            mediaCount = 1,
            kind = RelaySummary.Kind.CHAT,
            source = "微信",
            url = null,
            archiveItemId = itemId,
            last = RelaySummary.Last(
                sender = "User1",
                date = Instant.parse("2026-10-20T01:05:00Z"),
                text = "测试"
            ),
            anchor = "测试",
        )

        val json = RelaySummary.encode(summary)
        // 验证字段名大小写与 Swift 一致：archiveItemID、schemaVersion、messageCount
        assertTrue(json.contains("\"archiveItemID\": \"12345678-1234-1234-1234-1234567890AB\""))
        assertTrue(json.contains("\"schemaVersion\": 4"))
        assertTrue(json.contains("\"start\": \"2026-10-20T01:00:00Z\""))
        // null 的 url 不应该出现在输出中（explicitNulls = false）
        assertFalse(json.contains("\"url\""))

        val decoded = RelaySummary.decode(json)
        assertEquals(summary, decoded)
    }

    @Test
    fun hitsForwardLimitWhenMessageCountReaches100() {
        val summary100 = RelaySummary(
            title = "限额测试",
            messageCount = 100,
            kind = RelaySummary.Kind.CHAT,
        )
        assertTrue(summary100.hitsForwardLimit)

        val summary99 = RelaySummary(
            title = "限额测试",
            messageCount = 99,
            kind = RelaySummary.Kind.CHAT,
        )
        assertFalse(summary99.hitsForwardLimit)
    }

    @Test
    fun chatTitleResolutionRules() {
        // 1. 指定了 chatName
        assertEquals("产品讨论群的聊天", ObsidianNote.title("产品讨论群", null, "backup.zip"))
        assertEquals("产品讨论群的聊天", ObsidianNote.title("产品讨论群的聊天", null, "backup.zip"))

        // 2. 无 chatName，从 transcript records 生成
        val t1 = WeChatArchive.Transcript("path", "body", listOf(TranscriptRecord("甲", Instant.now(), "hi")))
        assertEquals("甲的聊天", ObsidianNote.title(null, t1, "backup.zip"))

        val t2 = WeChatArchive.Transcript(
            "path", "body",
            listOf(
                TranscriptRecord("甲", Instant.now(), "hi"),
                TranscriptRecord("乙", Instant.now(), "hello")
            )
        )
        assertEquals("甲与乙的聊天", ObsidianNote.title(null, t2, "backup.zip"))

        val t3 = WeChatArchive.Transcript(
            "path", "body",
            listOf(
                TranscriptRecord("甲", Instant.now(), "1"),
                TranscriptRecord("乙", Instant.now(), "2"),
                TranscriptRecord("丙", Instant.now(), "3")
            )
        )
        assertEquals("甲等3人的聊天", ObsidianNote.title(null, t3, "backup.zip"))

        // 3. 无 records 时使用文件名
        assertEquals("backup", ObsidianNote.title(null, null, "backup.zip"))
    }

    @Test
    fun shareOriginCardSummaryAndSourceIdentification(@TempDir tempDir: File) {
        val origin = ShareOrigin(
            url = "https://www.bilibili.com/video/BV1xx411c7mD",
            title = "精彩视频",
            text = "这是一段分享的视频描述"
        )
        origin.write(tempDir)

        val read = ShareOrigin.read(tempDir)
        assertNotNull(read)
        assertEquals("精彩视频", read!!.heading)
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD", read.url)

        val summary = RelaySummary.make(origin = read, otherFiles = 0)
        assertEquals(RelaySummary.Kind.LINK, summary.kind)
        assertEquals("精彩视频", summary.title)
        assertTrue(summary.preview.contains("🔗 bilibili.com"))

        val source = RelaySummary.source(origin = read, kind = RelaySummary.Kind.LINK, items = emptyList())
        assertEquals("哔哩哔哩", source)
    }
}

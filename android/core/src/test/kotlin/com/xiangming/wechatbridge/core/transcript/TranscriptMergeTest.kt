package com.xiangming.wechatbridge.core.transcript

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

class TranscriptMergeTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    private fun body(fixtureName: String): String {
        val file = fixture(fixtureName)
        val transcript = WeChatArchive.transcript(file, shanghai)
            ?: error("no transcript found in $fixtureName")
        return transcript.body
    }

    // ---- Ported from ios/Tests/TranscriptMergeTests.swift ----

    @Test
    fun testRenderRoundTrips() {
        val records = TranscriptRecord.parse(body("group-a.zip"), shanghai)
        assertEquals(8, records.size)
        val rendered = TranscriptMerge.render(records, shanghai)
        assertEquals(records, TranscriptRecord.parse(rendered, shanghai))
    }

    @Test
    fun testRenderMatchesWeChatLayout() {
        val input = "·甲\n2026年10月20日 09:00\n你好\n\n·乙\n2026年10月20日 09:01\n好\n"
        val records = TranscriptRecord.parse(input, shanghai)
        assertEquals(input, TranscriptMerge.render(records, shanghai))
    }

    @Test
    fun testInterleavedMergeIsTimeOrderedAndStable() {
        val merged = TranscriptMerge.mergedRecords(
            listOf(body("group-a.zip"), body("interleave.zip")),
            shanghai,
        )
        assertEquals(10, merged.size)
        assertEquals(merged.map { it.date }, merged.map { it.date }.sorted())
        // Same minute: the first export's message stays first.
        assertEquals("甲", merged[0].sender)
        assertEquals("插在第一条之后", merged[1].text)
        assertEquals("甲", merged[4].sender)
        assertEquals("插在中间", merged[5].text)
    }

    @Test
    fun testDuplicateExportMergesToSameCount() {
        val once = body("group-a.zip")
        val merged = TranscriptMerge.mergedRecords(listOf(once, once), shanghai)
        assertEquals(TranscriptRecord.parse(once, shanghai), merged)
    }

    // ---- Cross-day merge (group-a.zip + group-a-later.zip) from DeliveryPlannerTests / spec ----

    @Test
    fun testCrossDayMergeIsTimeOrdered() {
        val a = body("group-a.zip")
        val later = body("group-a-later.zip")

        val merged = TranscriptMerge.mergedRecords(listOf(a, later), shanghai)
        assertEquals(11, merged.size)
        assertEquals(merged.map { it.date }, merged.map { it.date }.sorted())

        // 10月20日 messages (group-a, 8 records)
        assertEquals("甲", merged[0].sender)
        assertEquals("早上好，今天讨论发布计划", merged[0].text)
        assertEquals("乙", merged[7].sender)
        assertEquals("[破涕为笑]", merged[7].text)

        // 10月21日 messages (group-a-later, 3 records)
        assertEquals("甲", merged[8].sender)
        assertEquals("昨天的结论再确认一下", merged[8].text)
        assertEquals("丙", merged[9].sender)
        assertEquals("[图片] 微信图片_20261020_1.png", merged[9].text)
        assertEquals("乙", merged[10].sender)
        assertEquals("没问题", merged[10].text)

        // Order of inputs should not change chronological result
        val mergedReversed = TranscriptMerge.mergedRecords(listOf(later, a), shanghai)
        assertEquals(merged, mergedReversed)
    }

    // ---- Convenience API and edge cases ----

    @Test
    fun testMergeStringApi() {
        val mergedText = TranscriptMerge.merge(
            body("group-a.zip"),
            body("interleave.zip"),
            zone = shanghai,
        )
        val parsed = TranscriptRecord.parse(mergedText, shanghai)
        assertEquals(10, parsed.size)
        assertEquals("插在第一条之后", parsed[1].text)
    }

    @Test
    fun testEmptyInputs() {
        assertEquals("", TranscriptMerge.render(emptyList(), shanghai))
        assertEquals(emptyList<TranscriptRecord>(), TranscriptMerge.mergedRecords(emptyList(), shanghai))
        assertEquals("", TranscriptMerge.merge(emptyList(), shanghai))
    }

    @Test
    fun testInvalidTranscriptThrows() {
        assertThrows(WeChatReadException::class.java) {
            TranscriptMerge.mergedRecords(listOf("invalid chat text"), shanghai)
        }
    }

    @Test
    fun testSingleRecordRender() {
        val record = TranscriptRecord(
            sender = "张三",
            date = Instant.parse("2026-10-20T01:00:00Z"),
            text = "这是一条测试消息",
        )
        val rendered = TranscriptMerge.render(listOf(record), shanghai)
        assertEquals("·张三\n2026年10月20日 09:00\n这是一条测试消息\n", rendered)
        assertEquals(listOf(record), TranscriptRecord.parse(rendered, shanghai))
    }
}

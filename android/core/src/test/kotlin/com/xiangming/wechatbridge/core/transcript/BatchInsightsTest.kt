package com.xiangming.wechatbridge.core.transcript

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

class BatchInsightsTest {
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

    @Test
    fun readsSingleZipArchive() {
        val insights = BatchInsights.read(listOf(fixture("group-a.zip")), shanghai)
        assertEquals(setOf("甲", "乙", "丙"), insights.senders)
        val expectedEnd = LocalDateTime.parse("2026-10-20T09:07:00").atZone(shanghai).toInstant()
        assertEquals(expectedEnd, insights.end)
    }

    @Test
    fun mergesMultipleZipsChronologically() {
        val insights = BatchInsights.read(
            listOf(fixture("group-a.zip"), fixture("group-a-later.zip")),
            shanghai,
        )
        assertEquals(setOf("甲", "乙", "丙"), insights.senders)
        val expectedEnd = LocalDateTime.parse("2026-10-21T10:02:00").atZone(shanghai).toInstant()
        assertEquals(expectedEnd, insights.end)
    }

    @Test
    fun ignoresNonZipFilesAndUnparsableArchives(@TempDir tempDir: File) {
        val textFile = File(tempDir, "notes.txt").apply {
            writeText("not a zip archive")
        }
        val emptyZip = File(tempDir, "empty.zip").apply {
            writeBytes(byteArrayOf(0x50, 0x4b, 0x05, 0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        }

        val insights = BatchInsights.read(
            listOf(
                textFile,
                fixture("files-only.zip"),
                fixture("not-wechat.zip"),
                emptyZip,
                fixture("group-a.zip"),
            ),
            shanghai,
        )

        assertEquals(setOf("甲", "乙", "丙"), insights.senders)
        val expectedEnd = LocalDateTime.parse("2026-10-20T09:07:00").atZone(shanghai).toInstant()
        assertEquals(expectedEnd, insights.end)
    }

    @Test
    fun emptyInputsProduceEmptyInsights() {
        val insights = BatchInsights.read(emptyList(), shanghai)
        assertTrue(insights.senders.isEmpty())
        assertNull(insights.end)
    }

    @Test
    fun batchInsightsMergeAndPlusOperator() {
        val t1 = LocalDateTime.parse("2026-10-20T09:00:00").atZone(shanghai).toInstant()
        val t2 = LocalDateTime.parse("2026-10-20T10:00:00").atZone(shanghai).toInstant()

        val i1 = BatchInsights(setOf("alice"), t1)
        val i2 = BatchInsights(setOf("bob"), t2)
        val i3 = BatchInsights(setOf("carol"), null)

        val merged = i1 + i2
        assertEquals(setOf("alice", "bob"), merged.senders)
        assertEquals(t2, merged.end)

        val mergedWithNull = i1.merge(i3)
        assertEquals(setOf("alice", "carol"), mergedWithNull.senders)
        assertEquals(t1, mergedWithNull.end)

        val nullWithNull = i3.merge(BatchInsights())
        assertEquals(setOf("carol"), nullWithNull.senders)
        assertNull(nullWithNull.end)
    }

    @Test
    fun normalizeSenderDelegatesToGroupName() {
        assertEquals("alice", BatchInsights.normalizeSender("  Alice  "))
        assertEquals("bob", BatchInsights.normalizeSender("Bob　")) // full-width space
        assertEquals("cafe", BatchInsights.normalizeSender("Café"))
        assertEquals("naive", BatchInsights.normalizeSender("naïve"))
        assertEquals("甲", BatchInsights.normalizeSender("甲"))
        assertEquals("", BatchInsights.normalizeSender("   "))
    }

    @Test
    fun propagatesCancellation() {
        class TestCancellation : RuntimeException("cancelled")

        assertThrows(TestCancellation::class.java) {
            BatchInsights.read(listOf(fixture("group-a.zip"))) {
                throw TestCancellation()
            }
        }
    }

}

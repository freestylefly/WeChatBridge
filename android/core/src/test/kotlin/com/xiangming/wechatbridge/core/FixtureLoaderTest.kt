package com.xiangming.wechatbridge.core

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FixtureLoaderTest {

    @Test
    fun readsGroupAZipBytesGreaterThanZero() {
        val file = FixtureLoader.file("group-a.zip")
        assertTrue(file.exists() && file.isFile, "group-a.zip should exist")
        val bytes = FixtureLoader.bytes("group-a.zip")
        assertTrue(bytes.isNotEmpty(), "group-a.zip bytes should be greater than 0")
    }

    @Test
    fun androidFixturesParseAtLeastOneRecord() {
        val fixtures = listOf("gbk-names.zip", "utf8-flag.zip", "data-descriptor.zip")
        for (name in fixtures) {
            val file = FixtureLoader.android(name)
            assertTrue(file.exists() && file.isFile, "$name should exist")

            val transcript = WeChatArchive.transcript(file)
            assertNotNull(transcript, "$name transcript should not be null")
            assertEquals("聊天记录.txt", transcript!!.path.substringAfterLast('/'))

            val records = transcript.records
            assertNotNull(records, "$name records should not be null")
            assertTrue(records!!.isNotEmpty(), "$name should have at least 1 record, got ${records.size}")
        }
    }
}

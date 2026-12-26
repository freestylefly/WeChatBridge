package com.xiangming.wechatbridge.core.collection

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId

class CollectionBatchMetadataTest {
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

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
    fun readsCountAndOrderedBoundsAcrossZips() {
        val a = fixture("group-a.zip")
        val later = fixture("group-a-later.zip")
        val metadata = CollectionBatchMetadata.read(listOf(later, a), zone)
        val recordsA = WeChatArchive.transcript(a, zone)?.records.orEmpty()
        val recordsLater = WeChatArchive.transcript(later, zone)?.records.orEmpty()
        val all = (recordsLater + recordsA).sortedBy { it.date }
        assertTrue(all.isNotEmpty())
        assertEquals(all.size, metadata.count)
        assertEquals(all.first(), metadata.first)
        assertEquals(all.last(), metadata.last)
    }

    @Test
    fun unreadableZipHidesCountButKeepsBounds() {
        val a = fixture("group-a.zip")
        val metadata = CollectionBatchMetadata.read(listOf(a, fixture("not-wechat.zip")), zone)
        assertNull(metadata.count)
        assertNotNull(metadata.first)
        assertNotNull(metadata.last)
    }

    @Test
    fun nonZipOrEmptyInputHasNoMetadata() {
        val none = CollectionBatchMetadata.read(emptyList(), zone)
        assertEquals(CollectionBatchMetadata(null, null, null), none)
        val notZip = File.createTempFile("collect", ".txt")
        try {
            notZip.writeText("x")
            assertEquals(CollectionBatchMetadata(null, null, null), CollectionBatchMetadata.read(listOf(notZip), zone))
        } finally {
            notZip.delete()
        }
        val corrupt = File.createTempFile("collect", ".ZIP")
        try {
            corrupt.writeText("not a zip")
            assertEquals(CollectionBatchMetadata(null, null, null), CollectionBatchMetadata.read(listOf(corrupt), zone))
        } finally {
            corrupt.delete()
        }
    }
}

package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.archive.ArchiveSource
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import java.io.File
import java.util.UUID

/**
 * Where an archive is unpacked for reading. Cached, not in persistent inbox storage:
 * the system may purge it, and every reader re-extracts when it is missing.
 */
object RelayFiles {
    data class Extracted(
        val directory: File,
        val names: List<String>,
    )

    var root: File = File(System.getProperty("java.io.tmpdir"), "wechatbridge-relay")

    fun directory(batchId: UUID): File = File(root, batchId.toString().uppercase())

    fun extract(file: File, batchId: UUID): Extracted {
        val dir = directory(batchId)
        val marker = File(dir, ".done")
        if (marker.exists()) {
            val content = marker.readText(Charsets.UTF_8)
            val names = if (content.isEmpty()) emptyList() else content.split("\n")
            return Extracted(dir, names)
        }
        dir.deleteRecursively()
        dir.mkdirs()
        val names = WeChatArchive.extract(file, dir)
        marker.writeText(names.joinToString("\n"), Charsets.UTF_8)
        return Extracted(dir, names)
    }

    fun extract(bytes: ByteArray, batchId: UUID): Extracted {
        val dir = directory(batchId)
        val marker = File(dir, ".done")
        if (marker.exists()) {
            val content = marker.readText(Charsets.UTF_8)
            val names = if (content.isEmpty()) emptyList() else content.split("\n")
            return Extracted(dir, names)
        }
        dir.deleteRecursively()
        dir.mkdirs()
        val names = WeChatArchive.extract(ArchiveSource.of(bytes), dir)
        marker.writeText(names.joinToString("\n"), Charsets.UTF_8)
        return Extracted(dir, names)
    }

    fun remove(batchId: UUID) {
        directory(batchId).deleteRecursively()
    }
}

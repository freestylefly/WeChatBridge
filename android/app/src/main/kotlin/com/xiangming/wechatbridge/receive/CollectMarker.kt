package com.xiangming.wechatbridge.receive

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * 「分批收集到微信流」: the receiver drops this empty file into the staging
 * batch before commit, so it rides inside the atomic rename and a batch is
 * never half marked. The collection ledger (A1.7) has one writer, the app,
 * which adopts marked batches it has not seen yet. Port of iOS `CollectMarker`.
 */
object CollectMarker {
    const val FILE_NAME = "collection-member"

    @Throws(IOException::class)
    fun mark(batchDirectory: File) {
        Files.write(
            File(batchDirectory, FILE_NAME).toPath(),
            ByteArray(0),
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
    }

    fun isMarked(batchDirectory: File): Boolean = File(batchDirectory, FILE_NAME).isFile
}

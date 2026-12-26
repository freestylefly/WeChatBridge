package com.xiangming.wechatbridge.core.collection

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import java.io.File
import java.time.ZoneId

/**
 * Message count and first/last message of a pending collection member, read
 * from its WeChat export zips. Port of Swift `CollectionBatchMetadata`.
 */
data class CollectionBatchMetadata(
    /** Total messages; null when no zip was read or any zip was unreadable. */
    val count: Int?,
    val first: TranscriptRecord?,
    val last: TranscriptRecord?,
) {
    companion object {
        fun read(files: List<File>, zone: ZoneId = ZoneId.systemDefault()): CollectionBatchMetadata {
            val transcripts: List<List<TranscriptRecord>?> = files
                .filter { it.extension.lowercase() == "zip" }
                .map { file ->
                    try {
                        WeChatArchive.transcript(file, zone)?.records
                    } catch (_: Exception) {
                        null
                    }
                }
            val records = transcripts.filterNotNull().flatten()
            // Stable sort: original order is preserved among equal minute timestamps.
            val ordered = records.sortedBy { it.date }
            return CollectionBatchMetadata(
                count = if (transcripts.isNotEmpty() && transcripts.all { it != null }) records.size else null,
                first = ordered.firstOrNull(),
                last = ordered.lastOrNull(),
            )
        }
    }
}

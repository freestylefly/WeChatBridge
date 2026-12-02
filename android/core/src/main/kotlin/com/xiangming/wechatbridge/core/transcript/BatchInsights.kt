package com.xiangming.wechatbridge.core.transcript

import com.xiangming.wechatbridge.core.WeChatReadException
import com.xiangming.wechatbridge.core.archive.ArchiveSource
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.scene.GroupName
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * The small amount of structure scenes need before anything is pasted: who
 * spoke, and when the exported range ended. Port of `WeChatBatchInsights`
 * and `WeChatBatchInsightsReader`
 * (macos/Sources/WeChatBridgeCore/WeChatBatchInsights.swift).
 */
data class BatchInsights(
    val senders: Set<String> = emptySet(),
    val end: Instant? = null,
) {
    /** Union of senders and the later end date. */
    fun merge(other: BatchInsights): BatchInsights = BatchInsights(
        senders = senders + other.senders,
        end = listOfNotNull(end, other.end).maxOrNull(),
    )

    operator fun plus(other: BatchInsights): BatchInsights = merge(other)

    companion object {
        val EMPTY = BatchInsights()

        /** Same key scenes and group memories use. */
        fun normalizeSender(raw: String): String = GroupName.normalizeSender(raw)

        /**
         * Reads insights from the `.zip` files among [files]. Anything else,
         * and any archive whose transcript cannot be read, contributes
         * nothing: insights hint at a scene, they never gate delivery.
         */
        fun read(
            files: Iterable<File>,
            zone: ZoneId = ZoneId.systemDefault(),
            checkCancellation: () -> Unit = {},
        ): BatchInsights = files
            .filter { it.extension.equals("zip", ignoreCase = true) }
            .fold(EMPTY) { result, file ->
                checkCancellation()
                // Opening the file may throw (Swift's `Data(contentsOf:)` does too);
                // only an unreadable archive is skipped.
                result + ArchiveSource.open(file).use { of(transcriptOrNull(it, zone, checkCancellation)) }
            }

        /** Same as [read] for in-memory or caller-owned archives (not closed here). */
        fun readSources(
            sources: Iterable<ArchiveSource>,
            zone: ZoneId = ZoneId.systemDefault(),
            checkCancellation: () -> Unit = {},
        ): BatchInsights = sources.fold(EMPTY) { result, source ->
            checkCancellation()
            result + of(transcriptOrNull(source, zone, checkCancellation))
        }

        private fun transcriptOrNull(
            source: ArchiveSource,
            zone: ZoneId,
            checkCancellation: () -> Unit,
        ): WeChatArchive.Transcript? = try {
            WeChatArchive.transcript(source, zone, checkCancellation)
        } catch (_: WeChatReadException) {
            null
        } catch (_: IOException) {
            null
        }

        private fun of(transcript: WeChatArchive.Transcript?): BatchInsights {
            if (transcript == null) return EMPTY
            val senders = transcript.records.orEmpty()
                .map { normalizeSender(it.sender) }
                .filterTo(LinkedHashSet()) { it.isNotEmpty() }
            return BatchInsights(senders, transcript.end)
        }
    }
}

package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import java.io.File
import java.util.UUID

/**
 * The parsed transcript plus the directory where its media files were unpacked.
 */
data class LoadedTranscript(
    val records: List<TranscriptRecord>,
    val text: String? = null,
    val mediaDirectory: File,
    val media: Map<String, String>,
) {
    fun file(name: String): File? = media[name]?.let { File(mediaDirectory, it) }

    companion object {
        fun load(batch: ReadyBatch): Result<LoadedTranscript>? {
            var fallback: Pair<File, WeChatArchive.Transcript>? = null
            for (item in batch.items) {
                if (!item.file.name.endsWith(".zip", ignoreCase = true) &&
                    !item.displayName.endsWith(".zip", ignoreCase = true)) continue
                try {
                    val transcript = WeChatArchive.transcript(item.file) ?: continue
                    if (transcript.records == null && fallback == null) {
                        fallback = item.file to transcript
                    }
                    val records = transcript.records ?: continue
                    return runCatching {
                        loaded(records = records, text = null, file = item.file, transcript = transcript, batchId = batch.id)
                    }
                } catch (e: Exception) {
                    return Result.failure(e)
                }
            }
            val (file, transcript) = fallback ?: return null
            return runCatching {
                loaded(records = emptyList(), text = transcript.body, file = file, transcript = transcript, batchId = batch.id)
            }
        }

        private fun loaded(
            records: List<TranscriptRecord>,
            text: String?,
            file: File,
            transcript: WeChatArchive.Transcript,
            batchId: UUID,
        ): LoadedTranscript {
            val extracted = RelayFiles.extract(file, batchId)
            val media = mutableMapOf<String, String>()
            for (name in extracted.names) {
                if (!name.endsWith("/") && name != transcript.path) {
                    val leaf = File(name).name
                    media[leaf] = name
                }
            }
            return LoadedTranscript(
                records = records,
                text = text,
                mediaDirectory = extracted.directory,
                media = media,
            )
        }
    }
}

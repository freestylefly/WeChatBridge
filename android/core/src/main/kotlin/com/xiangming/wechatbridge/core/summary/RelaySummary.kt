package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanner
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.note.ObsidianNote
import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.net.URI
import java.time.Instant
import java.util.UUID

/**
 * What a relay card shows, worked out once per batch and cached next to it.
 */
@Serializable
data class RelaySummary(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val title: String,
    val messageCount: Int? = null,
    val senders: List<String> = emptyList(),
    @Serializable(with = SummaryInstantSerializer::class)
    val start: Instant? = null,
    @Serializable(with = SummaryInstantSerializer::class)
    val end: Instant? = null,
    val preview: List<String> = emptyList(),
    val mediaCount: Int = 0,
    val kind: Kind,
    val source: String = ShareSource.FILES,
    val url: String? = null,
    @SerialName("archiveItemID")
    @Serializable(with = SummaryUuidSerializer::class)
    val archiveItemId: UUID? = null,
    val last: Last? = null,
    val anchor: String? = null,
) {
    @Serializable
    enum class Kind {
        @SerialName("chat")
        CHAT,
        @SerialName("text")
        TEXT,
        @SerialName("link")
        LINK,
        @SerialName("files")
        FILES,
    }

    @Serializable
    data class Last(
        val sender: String,
        @Serializable(with = SummaryInstantSerializer::class)
        val date: Instant,
        val text: String,
    )

    val parseFailed: Boolean get() = kind == Kind.FILES

    val hitsForwardLimit: Boolean get() = messageCount == SearchAnchor.FORWARD_LIMIT

    val counts: RelayCounts
        get() = RelayCounts(
            messageCount = messageCount,
            mediaCount = mediaCount,
            kindLabel = when {
                messageCount != null -> null
                kind == Kind.TEXT -> RelayCounts.KindLabel.TEXT
                kind == Kind.LINK && url != null -> RelayCounts.KindLabel.LINK
                else -> null
            }
        )

    fun store(directory: File) {
        val file = File(directory, CACHE_FILE_NAME)
        writeTo(file)
    }

    fun writeTo(file: File) {
        file.parentFile?.mkdirs()
        file.writeText(encode(this), Charsets.UTF_8)
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 4
        const val CACHE_FILE_NAME = "relay-cache.json"
        const val MEDIA_FOLDER = "聊天记录内的图片、视频和文件/"

        fun encode(summary: RelaySummary): String =
            summaryJson.encodeToString(serializer(), summary)

        fun decode(json: String): RelaySummary =
            summaryJson.decodeFromString(serializer(), json)

        fun cached(directory: File): RelaySummary? {
            val file = File(directory, CACHE_FILE_NAME)
            return loadFrom(file)
        }

        fun loadFrom(file: File): RelaySummary? {
            if (!file.exists()) return null
            return try {
                val summary = decode(file.readText(Charsets.UTF_8))
                if (summary.schemaVersion == CURRENT_SCHEMA_VERSION) summary else null
            } catch (_: Exception) {
                null
            }
        }

        fun make(batch: ReadyBatch): RelaySummary {
            var summary = makeContent(batch)
            summary = summary.copy(
                source = source(
                    origin = ShareOrigin.read(batch.directory),
                    kind = summary.kind,
                    items = batch.items
                )
            )
            return summary
        }

        fun source(origin: ShareOrigin?, kind: Kind, items: List<ReadyItem>): String {
            if (origin?.url != null) {
                return ShareSource.app(origin.url) ?: ShareSource.WEB
            }
            if (origin != null) return ShareSource.TEXT
            return when (kind) {
                Kind.CHAT, Kind.TEXT -> ShareSource.WECHAT
                Kind.LINK -> ShareSource.WEB
                Kind.FILES -> {
                    if (items.isNotEmpty() && items.all { DeliveryPlanner.isImage(it.displayName) }) {
                        ShareSource.IMAGES
                    } else {
                        ShareSource.FILES
                    }
                }
            }
        }

        private fun makeContent(batch: ReadyBatch): RelaySummary {
            val origin = ShareOrigin.read(batch.directory)
            if (origin != null) {
                val otherFiles = batch.items.count { it.contentType != ShareOrigin.NOTE_CONTENT_TYPE }
                return make(origin = origin, otherFiles = otherFiles)
            }

            var textCandidate: Triple<ReadyItem, File, WeChatArchive.Transcript>? = null
            for (item in batch.items) {
                if (!item.file.name.endsWith(".zip", ignoreCase = true) &&
                    !item.displayName.endsWith(".zip", ignoreCase = true)) continue
                val transcript = try {
                    WeChatArchive.transcript(item.file)
                } catch (_: Exception) {
                    null
                } ?: continue

                val records = transcript.records
                if (records == null) {
                    if (textCandidate == null) textCandidate = Triple(item, item.file, transcript)
                    continue
                }

                return make(
                    records = records,
                    transcript = transcript,
                    chatName = batch.chatName,
                    archiveName = item.displayName,
                    mediaCount = mediaCount(item.file, transcript, batch),
                    archiveItemId = item.id
                )
            }

            if (textCandidate != null) {
                val (item, file, transcript) = textCandidate
                return make(
                    text = transcript.body,
                    archiveName = item.displayName,
                    mediaCount = mediaCount(file, transcript, batch),
                    archiveItemId = item.id
                )
            }

            return RelaySummary(
                title = if (batch.items.size == 1) batch.items[0].displayName else "${batch.items.size} 个文件",
                messageCount = null,
                senders = emptyList(),
                start = null,
                end = null,
                preview = batch.items.take(2).map { it.displayName },
                mediaCount = batch.items.size,
                kind = Kind.FILES,
                archiveItemId = null
            )
        }

        fun make(
            records: List<TranscriptRecord>,
            transcript: WeChatArchive.Transcript,
            chatName: String?,
            archiveName: String,
            mediaCount: Int,
            archiveItemId: UUID?,
        ): RelaySummary {
            val anchor = SearchAnchor.anchor(records)
            val seen = mutableSetOf<String>()
            val senders = records.map { it.sender }.filter { seen.add(it) }
            val preview = records.take(2).map { record ->
                val line = record.text.lineSequence().firstOrNull() ?: ""
                "${record.sender}：${line}".take(40)
            }
            return RelaySummary(
                title = ObsidianNote.title(chatName, transcript, archiveName),
                messageCount = records.size,
                senders = senders,
                start = transcript.start,
                end = transcript.end,
                preview = preview,
                mediaCount = mediaCount,
                kind = Kind.CHAT,
                archiveItemId = archiveItemId,
                last = anchor?.let {
                    Last(
                        sender = it.record.sender,
                        date = it.record.date,
                        text = it.record.text.take(200)
                    )
                },
                anchor = anchor?.keyword
            )
        }

        private fun mediaCount(file: File, transcript: WeChatArchive.Transcript, batch: ReadyBatch): Int {
            val extracted = try {
                RelayFiles.extract(file, batch.id)
            } catch (_: Exception) {
                null
            }
            val media = extracted?.names?.count { it != transcript.path && !it.endsWith("/") } ?: 0
            return media + batch.items.size - 1
        }

        fun make(
            text: String,
            archiveName: String,
            mediaCount: Int,
            archiveItemId: UUID?,
        ): RelaySummary {
            val lines = text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
            val heading = lines.firstOrNull()?.dropWhile { it == '·' }?.trim() ?: ""
            return RelaySummary(
                title = if (heading.isEmpty()) archiveName else heading.take(40),
                messageCount = null,
                senders = emptyList(),
                start = null,
                end = null,
                preview = lines.drop(1).take(2).map { it.take(40) },
                mediaCount = mediaCount,
                kind = Kind.TEXT,
                archiveItemId = archiveItemId
            )
        }

        fun make(origin: ShareOrigin, otherFiles: Int): RelaySummary {
            val preview = mutableListOf<String>()
            if (origin.text != null) {
                val lines = origin.text.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != origin.heading }
                    .toList()
                val limit = if (origin.url == null) 2 else 1
                preview.addAll(lines.take(limit).map { it.take(40) })
            }
            val host = origin.url?.let { ShareSource.displayHost(it) }
            if (host != null) {
                preview.add("🔗 $host")
            }
            return RelaySummary(
                title = origin.heading,
                messageCount = null,
                senders = emptyList(),
                start = null,
                end = null,
                preview = preview,
                mediaCount = otherFiles,
                kind = Kind.LINK,
                url = origin.url,
                archiveItemId = null
            )
        }

        fun previewLines(summary: RelaySummary): List<String> {
            if (summary.kind != Kind.TEXT) return summary.preview
            var sawLink = false
            val result = mutableListOf<String>()
            for (line in summary.preview) {
                val trimmed = line.trim()
                val host = hostIfHttpUrl(trimmed)
                if (host != null) {
                    if (sawLink) continue
                    sawLink = true
                    result.add("🔗 $host")
                } else {
                    result.add(line)
                }
            }
            return result
        }

        private fun hostIfHttpUrl(str: String): String? {
            return try {
                if (!str.startsWith("http://", ignoreCase = true) && !str.startsWith("https://", ignoreCase = true)) {
                    return null
                }
                val uri = URI(str)
                uri.host ?: str.substringAfter("://").substringBefore('/').substringBefore(':')
            } catch (_: Exception) {
                null
            }
        }
    }
}

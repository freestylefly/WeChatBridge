package com.xiangming.wechatbridge.ui.detail

import android.graphics.BitmapFactory
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.summary.LoadedTranscript
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.MessageToken
import com.xiangming.wechatbridge.data.RelayEntry
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * 把一个批次读成详情页要显示的东西（对应 iOS `RelayDetailView.content` + `LoadedTranscript.load`）。
 *
 * 会解压压缩包、读文件，**只能在后台线程调用**。解压目录靠 `RelayFiles.root`
 * （`RelayStore` 初始化时已指向 `cacheDir/Relay`），已解压过的批次直接复用。
 */
class DetailLoader(
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** 读图片像素宽高（不解码像素）；读不出返回 null。 */
    private val imageBounds: (File) -> Pair<Int, Int>? = ::decodeImageBounds,
) {
    fun load(entry: RelayEntry): DetailContent {
        val batch = entry.batch
        val origin = ShareOrigin.read(batch.directory)
        if (entry.summary?.kind == RelaySummary.Kind.LINK || origin != null) return link(entry, origin)

        val loaded = LoadedTranscript.load(batch) ?: return notesOrFiles(batch)
        loaded.exceptionOrNull()?.let { error ->
            return DetailContent.Files(files(batch), error = error.message ?: error.toString())
        }
        val transcript = loaded.getOrThrow()
        transcript.text?.let { return DetailContent.PlainText(it) }
        return chat(transcript)
    }

    /**
     * 没有聊天压缩包：整批都是小文本文件（Android 把分享来的文字存成 .txt）就显示全文，
     * 否则列出文件。
     */
    private fun notesOrFiles(batch: ReadyBatch): DetailContent {
        val items = batch.items
        if (items.isNotEmpty() && items.all { isTextNote(it) }) {
            val texts = items.mapNotNull { runCatching { it.file.readText(Charsets.UTF_8) }.getOrNull() }
            if (texts.size == items.size) return DetailContent.PlainText(texts.joinToString("\n\n"))
        }
        return DetailContent.Files(files(batch))
    }

    private fun isTextNote(item: com.xiangming.wechatbridge.core.inbox.ReadyItem): Boolean {
        val name = item.displayName.lowercase()
        val textual = item.contentType == "text/plain" || name.endsWith(".txt") || name.endsWith(".md")
        return textual && item.byteCount <= MAX_NOTE_BYTES
    }

    private fun link(entry: RelayEntry, origin: ShareOrigin?): DetailContent.Link {
        val summary = entry.summary
        val batch = entry.batch
        return DetailContent.Link(
            title = origin?.title?.takeIf { it.isNotBlank() } ?: if (origin == null) summary?.title else null,
            url = origin?.url ?: summary?.url,
            text = origin?.text?.takeIf { it.isNotEmpty() },
            source = summary?.source,
            files = files(batch) { it.contentType != ShareOrigin.NOTE_CONTENT_TYPE },
        )
    }

    private fun files(batch: ReadyBatch, keep: (com.xiangming.wechatbridge.core.inbox.ReadyItem) -> Boolean = { true }): List<DetailFile> =
        batch.items.filter(keep).map { DetailFile(it.displayName, it.byteCount, it.file) }

    private fun chat(loaded: LoadedTranscript): DetailContent.Chat {
        val records = loaded.records
        val items = ArrayList<ChatItem>(records.size + 16)
        var previousDate: LocalDate? = null
        var previousSender: String? = null
        records.forEachIndexed { index, record ->
            val moment = record.date.atZone(zone)
            val date = moment.toLocalDate()
            val newDay = date != previousDate
            if (newDay) items += ChatItem.DateDivider(date, key = "d$index")
            items += ChatItem.Message(
                index = index,
                sender = record.sender,
                time = moment.toLocalTime(),
                showsSender = newDay || record.sender != previousSender,
                tokens = tokens(record.text, loaded),
            )
            previousDate = date
            previousSender = record.sender
        }
        return DetailContent.Chat(items, messageCount = records.size)
    }

    private fun tokens(body: String, loaded: LoadedTranscript): List<BubbleToken> =
        MessageToken.tokenize(body).map { token ->
            when (token) {
                is MessageToken.Text -> BubbleToken.Text(token.text)
                is MessageToken.Image -> {
                    val file = loaded.file(token.name)?.takeIf { it.isFile }
                    val bounds = file?.let(imageBounds)
                    BubbleToken.Image(token.name, file, bounds?.first ?: 0, bounds?.second ?: 0)
                }
                is MessageToken.Video -> BubbleToken.Video(token.name, loaded.file(token.name)?.takeIf { it.isFile })
                is MessageToken.File -> BubbleToken.Attachment(token.name, loaded.file(token.name)?.takeIf { it.isFile })
                is MessageToken.Link -> BubbleToken.Link(
                    token.title,
                    token.urlString,
                    token.url.host?.takeIf { it.isNotEmpty() } ?: token.urlString,
                )
                is MessageToken.Channels -> BubbleToken.Channels(token.title, token.urlString)
            }
        }
}

/** 只读图片文件头拿到宽高，不分配像素内存。 */
fun decodeImageBounds(file: File): Pair<Int, Int>? = runCatching {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
}.getOrNull()

private const val MAX_NOTE_BYTES = 1L shl 20

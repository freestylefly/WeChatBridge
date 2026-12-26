package com.xiangming.wechatbridge.ui.detail

import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/** 批次里的一个原始文件（文件批次、链接批次的附件）。 */
data class DetailFile(
    val name: String,
    val byteCount: Long,
    val file: File,
)

/** 一条消息正文切出来的一段：文字、图片、视频、文件、链接、视频号。 */
sealed interface BubbleToken {
    /** 普通文字；不认识的占位（如 `[破涕为笑]`）也在这里，原样保留。 */
    data class Text(val text: String) : BubbleToken

    /** [file] 为 null：压缩包里没带这张图。[widthPx]/[heightPx] 为 0：读不出尺寸。 */
    data class Image(val name: String, val file: File?, val widthPx: Int = 0, val heightPx: Int = 0) : BubbleToken

    data class Video(val name: String, val file: File?) : BubbleToken

    data class Attachment(val name: String, val file: File?) : BubbleToken

    data class Link(val title: String, val url: String, val host: String) : BubbleToken

    data class Channels(val title: String, val url: String) : BubbleToken
}

/** 聊天列表里的一行（LazyColumn 的一项）。 */
sealed interface ChatItem {
    /** 稳定 key：列表滚动与重组都靠它。 */
    val key: String

    data class DateDivider(val date: LocalDate, override val key: String) : ChatItem

    data class Message(
        val index: Int,
        val sender: String,
        val time: LocalTime,
        /** 与上一条同一发送者、同一天时不重复显示名字。 */
        val showsSender: Boolean,
        val tokens: List<BubbleToken>,
    ) : ChatItem {
        override val key: String get() = "m$index"
    }
}

/** 详情页正文的各种形态。 */
sealed interface DetailContent {
    /** 首次进入：正在解压 / 解析。 */
    data object Loading : DetailContent

    /** 这批记录已不存在（被删除）。 */
    data object Missing : DetailContent

    /** 聊天记录：气泡列表。[messageCount] 只数消息，不含日期分隔。 */
    data class Chat(val items: List<ChatItem>, val messageCount: Int) : DetailContent

    /** 不是聊天记录格式的文字压缩包：显示全文。 */
    data class PlainText(val text: String) : DetailContent

    /** 分享进来的链接 / 文字。 */
    data class Link(
        val title: String?,
        val url: String?,
        val text: String?,
        val source: String?,
        val files: List<DetailFile>,
    ) : DetailContent

    /** 纯文件批次（或读取失败时退化成文件清单）。[error] 非空：读取失败的原因。 */
    data class Files(val files: List<DetailFile>, val error: String? = null) : DetailContent
}

data class DetailUiState(
    val title: String? = null,
    val source: String? = null,
    val content: DetailContent = DetailContent.Loading,
)

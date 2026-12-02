package com.xiangming.wechatbridge.core.summary

import kotlinx.serialization.Serializable

/**
 * Structured counts of messages, media files and non-chat type labels.
 *
 * Avoids hardcoding non-localizable UI strings into the core data model while providing
 * typed access to counts and formatting support.
 */
@Serializable
data class RelayCounts(
    val messageCount: Int? = null,
    val mediaCount: Int = 0,
    val kindLabel: KindLabel? = null,
) {
    enum class KindLabel {
        TEXT,
        LINK,
    }

    /**
     * Formats counts for display using customizable formatters.
     * Defaults use standard Chinese copy aligned with iOS `RelayCardView.counts`.
     */
    fun format(
        messageFormat: (Int) -> String = { "$it 条消息" },
        textLabel: String = "文本",
        linkLabel: String = "链接",
        mediaFormat: (Int) -> String = { "$it 个附件" },
    ): String {
        val parts = mutableListOf<String>()
        if (messageCount != null) {
            parts.add(messageFormat(messageCount))
        } else when (kindLabel) {
            KindLabel.TEXT -> parts.add(textLabel)
            KindLabel.LINK -> parts.add(linkLabel)
            null -> {}
        }
        if (mediaCount > 0) {
            parts.add(mediaFormat(mediaCount))
        }
        return parts.joinToString(" · ")
    }
}

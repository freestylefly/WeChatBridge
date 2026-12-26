package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.transcript.TranscriptRecord

/**
 * WeChat forwards at most 100 messages at a time. The next batch starts right
 * after this one's last message, so its words go to the clipboard: pasted
 * into WeChat's chat search, they land the user where to select again.
 */
object SearchAnchor {
    const val FORWARD_LIMIT = 100

    data class Anchor(
        val record: TranscriptRecord,
        val keyword: String,
    )

    fun keyword(records: List<TranscriptRecord>): String? = anchor(records)?.keyword

    fun anchor(records: List<TranscriptRecord>): Anchor? {
        for (record in records.asReversed()) {
            val line = record.text.lineSequence().firstOrNull()?.trim() ?: ""
            if (line.isNotEmpty() && !line.startsWith("[")) {
                return Anchor(record, line.take(30))
            }
        }
        return null
    }
}

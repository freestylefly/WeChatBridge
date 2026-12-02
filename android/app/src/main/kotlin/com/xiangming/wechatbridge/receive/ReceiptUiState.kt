package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.transcript.TranscriptRecord
import java.time.Instant
import java.util.UUID

/** One message as the receipt shows it: sender, first line of text, time. */
data class MessagePreview(
    val sender: String,
    val text: String,
    val date: Instant,
) {
    companion object {
        const val TEXT_LIMIT = 40

        fun of(record: TranscriptRecord): MessagePreview {
            val line = record.text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            return MessagePreview(record.sender, line.take(TEXT_LIMIT), record.date)
        }
    }
}

/**
 * What the receipt card shows (consumed by A1.11's `ReceiptSheet`).
 * Pure data: wording is mapped from these fields in `:app` resources.
 */
sealed interface ReceiptUiState {
    /** 「分批收集到微信流」 entry, as opposed to the plain 「微信流」 save. */
    val collect: Boolean

    data class Importing(override val collect: Boolean) : ReceiptUiState

    /** 已存入中转站. */
    data class Saved(
        val batchId: UUID,
        override val collect: Boolean,
        val itemNames: List<String>,
        val byteCount: Long,
        /** Sum over the batch's WeChat archives; null when none parsed. */
        val messageCount: Int?,
        /** Non-TXT files inside those archives; null when there is no readable archive. */
        val attachmentCount: Int?,
        /** At least one ZIP in the batch is a recognisable WeChat export. */
        val isWeChatFormat: Boolean,
        /** At least one ZIP was kept but is not a WeChat export (saved anyway, shown as a plain file). */
        val hasNonWeChatArchive: Boolean,
        val first: MessagePreview?,
        val last: MessagePreview?,
        /**
         * 「已收第 N 批」: set for the 「分批收集」 entry once the app adopted the
         * batch, or after 「加入收集」 (`RelayStore.collectedBatchNumber`).
         */
        val collectedBatchNumber: Int? = null,
        /** Preferences' last target: 「投给上次目标」 shows only when there is one. */
        val lastTargetId: String? = null,
    ) : ReceiptUiState {
        val itemCount: Int get() = itemNames.size
    }

    /** 没有存入. Nothing was published; the reason is shown until dismissed or timed out. */
    data class NotSaved(
        val failure: ReceiveFailure,
        override val collect: Boolean,
    ) : ReceiptUiState

    companion object {
        fun from(outcome: ImportOutcome, collect: Boolean): ReceiptUiState = when (outcome) {
            is ImportOutcome.Failed -> NotSaved(outcome.failure, collect)
            is ImportOutcome.Saved -> {
                val weChat = outcome.archives.filter { it.isWeChatFormat }
                Saved(
                    batchId = outcome.batchId,
                    collect = outcome.collect,
                    itemNames = outcome.items.map { it.displayName },
                    byteCount = outcome.items.sumOf { it.byteCount },
                    messageCount = weChat.mapNotNull { it.messageCount }.takeIf { it.isNotEmpty() }?.sum(),
                    attachmentCount = weChat.mapNotNull { it.attachmentCount }.takeIf { it.isNotEmpty() }?.sum(),
                    isWeChatFormat = weChat.isNotEmpty(),
                    hasNonWeChatArchive = outcome.archives.any { !it.isWeChatFormat },
                    first = outcome.records.firstOrNull()?.let(MessagePreview::of),
                    last = outcome.records.takeIf { it.size > 1 }?.lastOrNull()?.let(MessagePreview::of),
                )
            }
        }
    }
}

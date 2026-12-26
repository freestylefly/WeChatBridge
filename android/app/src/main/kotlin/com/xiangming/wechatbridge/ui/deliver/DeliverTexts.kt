package com.xiangming.wechatbridge.ui.deliver

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.PickHint
import com.xiangming.wechatbridge.deliver.PromptClipboard
import com.xiangming.wechatbridge.deliver.RejectReason
import com.xiangming.wechatbridge.deliver.SendFeedback

@StringRes
internal fun formatNameRes(format: DeliveryFormat): Int = when (format) {
    DeliveryFormat.ARCHIVE -> R.string.format_archive
    DeliveryFormat.TRANSCRIPT_AND_IMAGES -> R.string.format_transcriptAndImages
    DeliveryFormat.TRANSCRIPT_ONLY -> R.string.format_transcriptOnly
    DeliveryFormat.INLINE_TEXT -> R.string.format_inlineText
    DeliveryFormat.KNOWLEDGE_NOTE -> R.string.format_knowledgeNote
    DeliveryFormat.FOLDER -> R.string.format_folder
}

@Composable
internal fun formatName(format: DeliveryFormat): String = stringResource(formatNameRes(format))

/**
 * 一次发送结果的提示文字（Snackbar）。[SendFeedback.Sent] 里提示词已复制到剪贴板时，
 * 一定要告诉用户可以去对方输入框粘贴。
 */
internal fun feedbackMessage(resources: Resources, feedback: SendFeedback, targetName: String): String = when (feedback) {
    is SendFeedback.Sent -> {
        val lines = buildList {
            if (feedback.total > 1) {
                add(
                    if (feedback.allSent) {
                        resources.getString(R.string.deliver_feedback_all_sent, feedback.total)
                    } else {
                        resources.getString(R.string.deliver_feedback_group_sent, feedback.group, feedback.total)
                    },
                )
            }
            if (feedback.clipboard is PromptClipboard.Result.Copied) {
                add(resources.getString(R.string.deliver_feedback_prompt_copied))
            } else if (feedback.hint.pastePrompt) {
                add(resources.getString(R.string.deliver_feedback_paste_manually))
            }
            when (feedback.hint.pick) {
                PickHint.NAMED_APP -> add(resources.getString(R.string.deliver_feedback_pick_named, targetName))
                PickHint.ANY_APP -> add(resources.getString(R.string.deliver_feedback_pick_any))
                PickHint.NONE -> Unit
            }
            if (feedback.textDropped) add(resources.getString(R.string.deliver_feedback_text_dropped))
        }
        lines.ifEmpty { listOf(resources.getString(R.string.deliver_feedback_sent, targetName)) }.joinToString("\n")
    }
    is SendFeedback.NotInstalled -> resources.getString(R.string.deliver_feedback_not_installed, targetName)
    is SendFeedback.Rejected -> resources.getString(
        when (feedback.reason) {
            RejectReason.EMPTY -> R.string.deliver_feedback_rejected_empty
            RejectReason.OUTSIDE_DELIVERIES -> R.string.deliver_feedback_rejected_outside
            RejectReason.MISSING_FILE -> R.string.deliver_feedback_rejected_missing
            RejectReason.TEXT_TOO_LARGE -> R.string.deliver_feedback_rejected_too_large
        },
    )
    is SendFeedback.LaunchFailed ->
        feedback.message?.let { resources.getString(R.string.deliver_feedback_launch_failed, it) }
            ?: resources.getString(R.string.deliver_feedback_launch_failed_unknown)
    SendFeedback.CollectionUnavailable -> resources.getString(R.string.deliver_feedback_collection_unavailable)
}

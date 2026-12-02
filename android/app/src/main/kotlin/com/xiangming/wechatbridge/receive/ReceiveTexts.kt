package com.xiangming.wechatbridge.receive

import android.content.res.Resources
import com.xiangming.wechatbridge.R

/** [ReceiveFailure] in words (strings_receive.xml), for Snackbars outside the receipt card. */
fun ReceiveFailure.message(resources: Resources): String = when (this) {
    ReceiveFailure.EmptyShare -> resources.getString(R.string.receive_failure_empty_share)
    is ReceiveFailure.TooManyItems -> resources.getString(R.string.receive_failure_too_many, UriImporter.MAX_ITEMS, count)
    is ReceiveFailure.EmptyFile -> resources.getString(R.string.receive_failure_empty_file, displayName)
    ReceiveFailure.Unreadable -> resources.getString(R.string.receive_failure_unreadable)
    ReceiveFailure.StorageFailed -> resources.getString(R.string.receive_failure_storage)
}

/** 「N 条消息」 for a chat export, else the first item's name (and how many there are). */
fun ReceiptUiState.Saved.shortDescription(resources: Resources): String {
    messageCount?.let { return resources.getQuantityString(R.plurals.receive_messages, it, it) }
    val first = itemNames.firstOrNull() ?: return resources.getQuantityString(R.plurals.receive_files, 0, 0)
    return if (itemCount > 1) resources.getQuantityString(R.plurals.drop_names_more, itemCount, first, itemCount) else first
}

/** The Snackbar line for one drop. */
fun DropResult.message(resources: Resources): String = when (this) {
    is DropResult.Failed -> resources.getString(R.string.drop_failed, failure.message(resources))
    is DropResult.Saved -> {
        val what = receipt.shortDescription(resources)
        when {
            collectedBatchNumber != null -> resources.getString(R.string.drop_collected, collectedBatchNumber, what)
            notJoined -> resources.getString(R.string.drop_saved_not_collected, what)
            else -> resources.getString(R.string.drop_saved, what)
        }
    }
}

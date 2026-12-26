package com.xiangming.wechatbridge.receive

import android.content.Context
import android.content.Intent
import com.xiangming.wechatbridge.MainActivity
import java.util.UUID

/**
 * 「投给上次目标」: open the app straight on the delivery panel for these
 * batches, with [targetId] preselected. Carried as [MainActivity] intent
 * extras; `AppNav` navigates to `Routes.deliver` on arrival.
 */
data class DeliverLaunch(
    val batchIds: List<String>,
    val targetId: String?,
) {
    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
        action = ACTION
        putExtra(EXTRA_BATCH_IDS, batchIds.toTypedArray())
        targetId?.let { putExtra(EXTRA_TARGET_ID, it) }
        // MainActivity is singleTask in its own task; the receiver runs in another.
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    companion object {
        const val ACTION = "com.xiangming.wechatbridge.action.DELIVER"
        const val EXTRA_BATCH_IDS = "com.xiangming.wechatbridge.extra.BATCH_IDS"
        const val EXTRA_TARGET_ID = "com.xiangming.wechatbridge.extra.TARGET_ID"

        fun of(batchId: UUID, targetId: String?) = DeliverLaunch(listOf(batchId.toString().uppercase()), targetId)

        /**
         * Null unless the intent is ours and names at least one batch. Only
         * UUIDs pass: the ids end up in a route, and MainActivity is exported.
         */
        fun parse(intent: Intent?): DeliverLaunch? {
            if (intent == null || intent.action != ACTION) return null
            val ids = intent.getStringArrayExtra(EXTRA_BATCH_IDS).orEmpty()
                .filter { runCatching { UUID.fromString(it) }.isSuccess }
                .distinct()
            if (ids.isEmpty()) return null
            val target = intent.getStringExtra(EXTRA_TARGET_ID)?.trim()?.takeIf { it.isNotEmpty() }
            return DeliverLaunch(ids, target)
        }
    }
}

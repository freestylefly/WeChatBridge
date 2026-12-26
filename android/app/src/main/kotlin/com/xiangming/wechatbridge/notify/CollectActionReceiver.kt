package com.xiangming.wechatbridge.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.xiangming.wechatbridge.App
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The notification's 「放弃」. Not exported: only our own PendingIntent reaches it.
 * The ledger write runs in the app scope; [goAsync] keeps the process up meanwhile.
 */
class CollectActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ABANDON) return
        val id = intent.getStringExtra(EXTRA_COLLECTION_ID)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val app = context.applicationContext as App
        if (id == null) {
            CollectNotification.cancel(app)
            return
        }
        val pending = goAsync()
        app.container.appScope.launch {
            try {
                CollectNotification.abandon(app, app.container.relayStore, id)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ABANDON = "com.xiangming.wechatbridge.action.COLLECT_ABANDON"
        const val EXTRA_COLLECTION_ID = "com.xiangming.wechatbridge.extra.COLLECTION_ID"

        fun abandonIntent(context: Context, collectionId: UUID): Intent =
            Intent(context, CollectActionReceiver::class.java)
                .setAction(ACTION_ABANDON)
                .putExtra(EXTRA_COLLECTION_ID, collectionId.toString())
    }
}

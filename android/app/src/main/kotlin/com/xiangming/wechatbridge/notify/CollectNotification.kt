package com.xiangming.wechatbridge.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.MainActivity
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.DeliverLaunch
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The ongoing 「收集中 · N 批」 notification while a collection is open
 * (android-plan A4.4). Actions: 「完成并投递」 opens the delivery panel through
 * [DeliverLaunch]; 「放弃」 goes to [CollectActionReceiver].
 *
 * Without notification permission (Android 13+) or with notifications off,
 * nothing is posted and nothing is asked: the permission request belongs to
 * onboarding, and the whole flow still works inside the app.
 */
object CollectNotification {
    const val CHANNEL_ID = "collect"
    const val NOTIFICATION_ID = 0x0C011EC7

    private const val REQUEST_DELIVER = 1
    private const val REQUEST_ABANDON = 2
    private const val REQUEST_OPEN = 3

    private val restored = AtomicBoolean(false)

    /** Mirrors the store's open collection: posts or updates it, or cancels when none is open. */
    fun sync(context: Context, store: RelayStore) {
        val current = store.currentCollection
        update(context, current, current?.let(store::orderedBatchIds).orEmpty())
    }

    /** [orderedIds] is what 「完成并投递」 hands to the delivery panel, in merge order. */
    fun update(context: Context, collection: BatchCollection?, orderedIds: List<UUID>) {
        if (collection == null || collection.status != BatchCollection.Status.COLLECTING || collection.batchIDs.isEmpty()) {
            cancel(context)
            return
        }
        if (!canPost(context)) return
        ensureChannel(context)
        post(context, build(context, collection, orderedIds.ifEmpty { collection.batchIDs }))
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    /** 「放弃」 from the notification or the detail page: the group goes, its batches stay in the relay. */
    suspend fun abandon(context: Context, store: RelayStore, collectionId: UUID) {
        store.forgetCollection(collectionId)
        sync(context, store)
    }

    /**
     * Interruption recovery: once per process, reload the store and keep the
     * notification in step with the ledger from then on (so a delivery that
     * ends the collection elsewhere also clears it). Call from `App.onCreate`
     * after the container exists.
     */
    fun restore(context: Context) {
        if (!restored.compareAndSet(false, true)) return
        val app = context.applicationContext as App
        val container = app.container
        container.appScope.launch {
            val store = container.relayStore
            store.reload()
            store.ledger.collect { sync(app, store) }
        }
    }

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(context.getString(R.string.collect_channel_name))
            .setDescription(context.getString(R.string.collect_channel_description))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun build(context: Context, collection: BatchCollection, orderedIds: List<UUID>) =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_wechatbridge)
            .setContentTitle(context.getString(R.string.collect_notification_title, collection.batchIDs.size))
            .setContentText(context.getString(R.string.collect_notification_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.collect_notification_text)))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(R.string.collect_notification_deliver), deliver(context, orderedIds))
            .addAction(0, context.getString(R.string.collect_notification_abandon), abandonIntent(context, collection.id))
            .build()

    @SuppressLint("MissingPermission") // checked in canPost
    private fun post(context: Context, notification: android.app.Notification) {
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Straight to MainActivity, which opens the delivery panel for these batches. */
    internal fun deliver(context: Context, orderedIds: List<UUID>): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_DELIVER,
        DeliverLaunch(orderedIds.map { it.toString().uppercase() }, targetId = null).intent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal fun abandonIntent(context: Context, collectionId: UUID): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_ABANDON,
        CollectActionReceiver.abandonIntent(context, collectionId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

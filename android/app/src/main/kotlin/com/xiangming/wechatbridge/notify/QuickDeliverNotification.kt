package com.xiangming.wechatbridge.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.QuickDeliver
import com.xiangming.wechatbridge.receive.DeliverLaunch
import java.time.Instant
import java.util.UUID

/**
 * 「已存入 · 投给 X」: after a plain save, one notification whose tap opens the
 * delivery panel with the last target preselected (android-plan A4.7).
 *
 * The [PendingIntent] points straight at `MainActivity` via [DeliverLaunch.intent]
 * (Android 12+ forbids notification trampolines). The panel only preselects, so
 * cancelling the target app's chooser leaves the user on the panel; the
 * [QuickDeliver.Ledger] keeps each batch to one notification and one hand-off.
 *
 * Without notification permission nothing is posted: the save has succeeded anyway.
 */
object QuickDeliverNotification {
    const val CHANNEL_ID = "quick_deliver"

    /** Fixed id; the batch string is the tag, so each batch has its own slot. */
    const val NOTIFICATION_ID = 0x51D

    private val lock = Any()
    private var ledger = QuickDeliver.Ledger()

    /**
     * Posts the notification for [batchId] if [QuickDeliver.decide] allows it and
     * notifications are permitted. [others] become action buttons (iOS's
     * 「长按换目标」), up to [QuickDeliver.MAX_TARGETS] including the main target.
     * Returns whether a notification was posted.
     */
    fun post(
        context: Context,
        batchId: UUID,
        targetId: String,
        targetName: String,
        head: String? = null,
        others: List<QuickDeliver.Target> = emptyList(),
        collect: Boolean = false,
        enabled: Boolean = true,
        savedAt: Instant = Instant.now(),
        now: Instant = Instant.now(),
    ): Boolean {
        val target = QuickDeliver.Target(targetId, targetName)
        if (!canNotify(context)) return false
        synchronized(lock) {
            val decision = QuickDeliver.decide(enabled, collect, target, batchId, savedAt, now, ledger)
            if (decision !is QuickDeliver.Decision.Post) return false
            ledger.markPosted(batchId)
        }
        val app = context.applicationContext
        ensureChannel(app)
        val targets = (listOf(target) + others.filter { it.id != targetId && it.id.isNotBlank() })
            .distinctBy { it.id }
            .let(QuickDeliver::targets)
        val content = QuickDeliver.content(batchId, head.orEmpty(), targets)
        val text = when (val body = content.body) {
            is QuickDeliver.Body.DeliverTo ->
                if (body.head.isBlank()) app.getString(R.string.quick_deliver_body, body.targetName)
                else app.getString(R.string.quick_deliver_body_with_head, body.head, body.targetName)
            is QuickDeliver.Body.OpenPanel -> body.head
        }
        val builder = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_wechatbridge)
            .setContentTitle(app.getString(R.string.quick_deliver_title, targetName))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(QuickDeliver.EXPIRY.toMillis())
            .setContentIntent(pendingIntent(app, batchId, targetId))
        // The first target is the body tap; the buttons offer the rest.
        content.actions.drop(1).forEach { action ->
            builder.addAction(
                0,
                app.getString(R.string.quick_deliver_action, action.target.name),
                pendingIntent(app, batchId, action.target.id),
            )
        }
        return try {
            NotificationManagerCompat.from(app).notify(tag(batchId), NOTIFICATION_ID, builder.build())
            true
        } catch (_: SecurityException) {
            // Permission revoked between the check and the post.
            false
        }
    }

    /** Removes [batchId]'s notification, if any; it is not posted again. */
    fun cancel(context: Context, batchId: UUID) {
        synchronized(lock) { ledger.dismiss(batchId) }
        NotificationManagerCompat.from(context.applicationContext).cancel(tag(batchId), NOTIFICATION_ID)
    }

    /**
     * Call when a [DeliverLaunch] arrives (notification tap or the receipt's
     * 「投给上次目标」). Returns the batches whose quick launch is used for the
     * first time; a batch already used (an intent re-delivered from recents)
     * is left out, so the caller can open the panel without preselecting again.
     * Either way the notification goes away.
     */
    fun onLaunched(context: Context, launch: DeliverLaunch): List<String> {
        val manager = NotificationManagerCompat.from(context.applicationContext)
        return launch.batchIds.filter { raw ->
            val id = runCatching { UUID.fromString(raw) }.getOrNull() ?: return@filter false
            val first = synchronized(lock) { ledger.consume(id) }
            manager.cancel(tag(id), NOTIFICATION_ID)
            first
        }
    }

    /** Runtime permission on 13+, and the user's app-level switch everywhere. */
    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun tag(batchId: UUID): String = QuickDeliver.batchString(batchId)

    /** Distinct per batch and target: PendingIntents that differ only in extras would be merged. */
    internal fun pendingIntent(context: Context, batchId: UUID, targetId: String): PendingIntent =
        PendingIntent.getActivity(
            context,
            (tag(batchId) + "/" + targetId).hashCode(),
            DeliverLaunch.of(batchId, targetId).intent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.quick_deliver_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = context.getString(R.string.quick_deliver_channel_description) }
        manager.createNotificationChannel(channel)
    }

    /** Tests only: forget every batch. */
    internal fun resetForTest() {
        synchronized(lock) {
            ledger = QuickDeliver.Ledger()
        }
    }
}

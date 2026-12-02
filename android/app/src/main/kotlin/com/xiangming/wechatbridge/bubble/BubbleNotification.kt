package com.xiangming.wechatbridge.bubble

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xiangming.wechatbridge.MainActivity
import com.xiangming.wechatbridge.R

/**
 * The foreground service's quiet notification (channel `bubble`, minimum
 * importance): keeps the process alive and serves as a zero-overlay trigger
 * to open the staged panel directly over the foreground app.
 */
internal object BubbleNotification {
    const val CHANNEL_ID = "bubble"
    const val NOTIFICATION_ID = 0x0B0BB1E

    private const val REQUEST_OPEN_APP = 1
    private const val REQUEST_HIDE = 2
    private const val REQUEST_OPEN_PANEL = 3

    fun build(context: Context, stagedCount: Int): Notification {
        ensureChannel(context)
        val text = if (stagedCount > 0) {
            context.resources.getQuantityString(R.plurals.bubble_notification_text, stagedCount, stagedCount)
        } else {
            context.getString(R.string.bubble_notification_text_empty)
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_wechatbridge)
            .setContentTitle(context.getString(R.string.bubble_notification_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setContentIntent(openPanel(context))
            .addAction(0, context.getString(R.string.bubble_notification_open_panel), openPanel(context))
            .addAction(0, context.getString(R.string.bubble_notification_open_app), openApp(context))
            .addAction(0, context.getString(R.string.bubble_notification_hide), hide(context))
            .build()
    }

    /** Refreshes the count; skipped when notifications are not allowed. */
    @SuppressLint("MissingPermission") // checked in canPost
    fun update(context: Context, stagedCount: Int) {
        if (!canPost(context)) return
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, build(context, stagedCount)) }
    }

    private fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureChannel(context: Context) {
        val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_MIN)
            .setName(context.getString(R.string.bubble_channel_name))
            .setDescription(context.getString(R.string.bubble_channel_description))
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    private fun openPanel(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_PANEL,
        BubblePanelTriggerActivity.intent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_APP,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun hide(context: Context): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_HIDE,
        Intent(context, BubbleService::class.java).setAction(BubbleService.ACTION_HIDE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

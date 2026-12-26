package com.xiangming.wechatbridge.notify

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.MainActivity
import com.xiangming.wechatbridge.core.deliver.QuickDeliver
import com.xiangming.wechatbridge.receive.DeliverLaunch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickDeliverNotificationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val batch = UUID.fromString("0B2E5C3A-1D4F-4E6A-9B7C-8D9E0F1A2B3C")

    @Before
    fun setUp() {
        QuickDeliverNotification.resetForTest()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun posted() = shadowOf(manager).getNotification(QuickDeliverNotification.tag(batch), QuickDeliverNotification.NOTIFICATION_ID)

    @Test
    fun postsOnTheQuickDeliverChannelWithPermission() {
        assertTrue(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
        val notification = posted()
        assertNotNull(notification)
        assertEquals("quick_deliver", notification.channelId)
        assertNotNull(manager.getNotificationChannel("quick_deliver"))
        assertEquals("已存入 · 投给 豆包", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun tapOpensMainActivityOnTheDeliverPanelWithTheTarget() {
        QuickDeliverNotification.post(context, batch, "doubao", "豆包")
        val pending = shadowOf(posted()!!.contentIntent)
        assertTrue(pending.isActivityIntent)
        val intent = pending.savedIntent
        assertEquals(MainActivity::class.java.name, intent.component!!.className)
        assertEquals(DeliverLaunch.ACTION, intent.action)
        assertEquals(DeliverLaunch(listOf(batch.toString().uppercase()), "doubao"), DeliverLaunch.parse(intent))
    }

    @Test
    fun otherTargetsBecomeActionsPointingAtMainActivity() {
        val others = listOf(QuickDeliver.Target("chatgpt", "ChatGPT"), QuickDeliver.Target("doubao", "重复"), QuickDeliver.Target("qwen", "千问"), QuickDeliver.Target("claude", "Claude"))
        QuickDeliverNotification.post(context, batch, "doubao", "豆包", head = "group-a.zip", others = others)
        val notification = posted()!!
        assertEquals("group-a.zip · 点一下投递到「豆包」", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertEquals(listOf("投递到「ChatGPT」", "投递到「千问」"), notification.actions.map { it.title.toString() })
        val target = DeliverLaunch.parse(shadowOf(notification.actions[0].actionIntent).savedIntent)!!.targetId
        assertEquals("chatgpt", target)
    }

    @Test
    fun withoutPermissionNothingIsPosted() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        // Granting later still allows this batch: a silent skip is not a post.
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
    }

    @Test
    fun appLevelSwitchOffPostsNothing() {
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun rulesSkipCollectDisabledAndExpired() {
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包", collect = true))
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包", enabled = false))
        val now = Instant.now()
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包", savedAt = now - Duration.ofHours(2), now = now))
        assertFalse(QuickDeliverNotification.post(context, batch, "", "空"))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun postsOnceAndNotAfterTheLaunchWasUsed() {
        assertTrue(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))

        val launch = DeliverLaunch.of(batch, "doubao")
        assertEquals(launch.batchIds, QuickDeliverNotification.onLaunched(context, launch))
        assertNull(posted())
        // Re-delivered intent (recents): not a fresh hand-off; nothing is re-posted.
        assertEquals(emptyList<String>(), QuickDeliverNotification.onLaunched(context, launch))
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun cancelRemovesAndKeepsItHandled() {
        QuickDeliverNotification.post(context, batch, "doubao", "豆包")
        QuickDeliverNotification.cancel(context, batch)
        assertNull(posted())
        assertFalse(QuickDeliverNotification.post(context, batch, "doubao", "豆包"))
    }
}

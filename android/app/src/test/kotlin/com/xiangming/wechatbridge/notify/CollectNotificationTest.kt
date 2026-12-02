package com.xiangming.wechatbridge.notify

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.DeliverLaunch
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import com.xiangming.wechatbridge.ui.collection.CollectionUiState
import com.xiangming.wechatbridge.ui.collection.CollectionViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** A4.4: 「收集中 · N 批」 follows the open collection; 放弃 and 移出 keep it in step. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CollectNotificationTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter
    private val clock: Clock = Clock.fixed(Instant.now(), ZoneOffset.UTC)

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        inbox = Inbox(File(temp.root, "files/inbox"))
        importer = UriImporter(inbox, buildVersion = "1")
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun TestScope.store(): RelayStore = RelayStore(
        inbox = inbox,
        relayFilesRoot = File(temp.root, "cache/Relay"),
        deliveriesDirectory = File(temp.root, "cache/deliveries"),
        scope = this,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = clock,
    )

    /** What the 「分批收集到微信流」 entry does: a marked save, then the store adopts it. */
    private suspend fun collectBatch(store: RelayStore, text: String): UUID {
        val id = (importer.importBlocking(listOf(ShareItem.Text(text)), collect = true) as ImportOutcome.Saved).batchId
        assertNotNull(store.adoptCollected(id))
        CollectNotification.sync(app, store)
        return id
    }

    private fun posted(): List<Notification> =
        shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    private fun title(notification: Notification): String =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    @Test
    fun threeCollectedBatchesShowCollectingThreeBatches() = runTest {
        val store = store()
        store.reload()
        collectBatch(store, "一")
        assertEquals("收集中 · 1 批", title(posted().single()))
        collectBatch(store, "二")
        collectBatch(store, "三")

        val notification = posted().single()
        assertEquals("收集中 · 3 批", title(notification))
        assertEquals(CollectNotification.CHANNEL_ID, notification.channelId)
        assertEquals("collect", notification.channelId)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(listOf("完成并投递", "放弃"), notification.actions.map { it.title.toString() })
        advanceUntilIdle()
    }

    @Test
    fun deliverActionOpensTheDeliveryPanelForTheCollection() = runTest {
        val store = store()
        store.reload()
        val a = collectBatch(store, "一")
        val b = collectBatch(store, "二")
        val deliver = posted().single().actions.first().actionIntent
        val intent = shadowOf(deliver).savedIntent
        assertEquals("com.xiangming.wechatbridge.MainActivity", intent.component?.className)
        val launch = DeliverLaunch.parse(intent)!!
        assertEquals(setOf(a, b).map { it.toString().uppercase() }.toSet(), launch.batchIds.toSet())
        assertNull(launch.targetId)
        val abandon = shadowOf(posted().single().actions[1].actionIntent).savedIntent
        assertEquals(CollectActionReceiver::class.java.name, abandon.component?.className)
        assertEquals(store.currentCollection!!.id.toString(), abandon.getStringExtra(CollectActionReceiver.EXTRA_COLLECTION_ID))
        advanceUntilIdle()
    }

    @Test
    fun abandoningCancelsTheNotificationAndKeepsTheBatches() = runTest {
        val store = store()
        store.reload()
        val a = collectBatch(store, "一")
        collectBatch(store, "二")
        val collection = store.currentCollection!!.id
        assertEquals(1, posted().size)

        CollectNotification.abandon(app, store, collection)

        assertTrue(posted().isEmpty())
        assertNull(store.currentCollection)
        assertNotNull(store.entry(a))
        advanceUntilIdle()
    }

    @Test
    fun removingABatchUpdatesTheCount() = runTest {
        val store = store()
        store.reload()
        collectBatch(store, "一")
        val b = collectBatch(store, "二")
        collectBatch(store, "三")
        val id = store.currentCollection!!.id
        val viewModel = CollectionViewModel(id, store, onChanged = { CollectNotification.sync(app, store) })
        assertEquals(3, viewModel.initial.rows.size)

        viewModel.removeNow(b)

        assertEquals("收集中 · 2 批", title(posted().single()))
        val state = viewModel.initial
        assertEquals(2, state.rows.size)
        assertEquals(listOf(1, 2), state.rows.map { it.number })
        assertTrue(b !in state.rows.map { it.id })
        assertNotNull(store.entry(b))
        advanceUntilIdle()
    }

    @Test
    fun removingTheLastBatchCancels() = runTest {
        val store = store()
        store.reload()
        val a = collectBatch(store, "一")
        val viewModel = CollectionViewModel(store.currentCollection!!.id, store, onChanged = { CollectNotification.sync(app, store) })
        viewModel.removeNow(a)
        assertTrue(posted().isEmpty())
        advanceUntilIdle()
    }

    @Test
    fun withoutPermissionNothingIsPosted() = runTest {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val store = store()
        store.reload()
        collectBatch(store, "一")
        assertTrue(posted().isEmpty())
        // The flow itself still works in the app.
        assertEquals(1, store.currentCollection!!.batchIDs.size)
        advanceUntilIdle()
    }

    @Test
    fun noOpenCollectionCancels() = runTest {
        val store = store()
        store.reload()
        collectBatch(store, "一")
        CollectNotification.update(app, null, emptyList())
        assertTrue(posted().isEmpty())
        advanceUntilIdle()
    }

    @Test
    fun lastBatchOfExactlyOneHundredOffersTheNextKeyword() = runTest {
        val store = store()
        store.reload()
        val a = collectBatch(store, "一")
        val b = collectBatch(store, "二")
        val collection = store.currentCollection!!
        val t0 = Instant.parse("2026-11-20T10:00:00Z")
        fun chat(count: Int, start: Instant, keyword: String) = RelaySummary(
            title = "群",
            messageCount = count,
            start = start,
            end = start.plusSeconds(600),
            preview = listOf("甲：第一句"),
            kind = RelaySummary.Kind.CHAT,
            last = RelaySummary.Last("乙", start.plusSeconds(600), "$keyword 的全文"),
            anchor = keyword,
        )
        val entries = store.entries.value.map {
            when (it.id) {
                a -> it.copy(summary = chat(100, t0.plusSeconds(3600), "后一批末句"))
                b -> it.copy(summary = chat(60, t0, "前一批末句"))
                else -> it
            }
        }
        // The batch with the latest messages decides, whatever order they were added in.
        val full = CollectionUiState.build(collection.id, listOf(collection), entries)
        assertEquals("后一批末句", full.nextAnchor?.keyword)
        assertEquals("乙", full.nextAnchor?.sender)
        assertEquals(listOf(b, a), full.orderedIds)
        assertEquals(160, full.messageCount)

        val short = entries.map { if (it.id == a) it.copy(summary = chat(99, t0.plusSeconds(3600), "x")) else it }
        assertNull(CollectionUiState.build(collection.id, listOf(collection), short).nextAnchor)
        advanceUntilIdle()
    }

    @Test
    fun unknownCollectionHasNoState() {
        val state = CollectionUiState.build(UUID.randomUUID(), emptyList(), emptyList())
        assertNull(state.collection)
        assertTrue(!state.canDeliver)
    }
}

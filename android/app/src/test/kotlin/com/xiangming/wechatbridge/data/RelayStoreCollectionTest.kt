package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Receipt 「加入收集」 and the 「分批收集」 entry's 「已收第 N 批」 (iOS `addToCollection`, `CollectMarker.batchNumber`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RelayStoreCollectionTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter
    private val clock: Clock = Clock.fixed(Instant.now(), ZoneOffset.UTC)

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
        importer = UriImporter(inbox, buildVersion = "1")
    }

    private fun TestScope.store(): RelayStore = RelayStore(
        inbox = inbox,
        relayFilesRoot = File(temp.root, "cache/Relay"),
        deliveriesDirectory = File(temp.root, "cache/deliveries"),
        scope = this,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = clock,
    )

    private fun save(text: String, collect: Boolean = false): UUID =
        (importer.importBlocking(listOf(ShareItem.Text(text)), collect) as ImportOutcome.Saved).batchId

    @Test
    fun firstAddStartsACollectionAndLaterAddsContinueIt() = runTest {
        val a = save("一")
        val b = save("二")
        val store = store()
        store.reload()
        assertNull(store.currentCollection)
        assertNull(store.collectedBatchNumber(a))

        assertEquals(1, store.collect(a))
        val opened = store.currentCollection!!
        assertEquals(listOf(a), opened.batchIDs)

        assertEquals(2, store.collect(b))
        assertEquals(opened.id, store.currentCollection!!.id)
        assertEquals(listOf(a, b), store.currentCollection!!.batchIDs)
        assertEquals(2, store.collectedBatchNumber(a))
        advanceUntilIdle()
    }

    @Test
    fun addingTheSameBatchTwiceKeepsItOnce() = runTest {
        val a = save("一")
        val store = store()
        store.reload()
        assertEquals(1, store.collect(a))
        assertEquals(1, store.collect(a))
        assertEquals(listOf(a), store.currentCollection!!.batchIDs)
        advanceUntilIdle()
    }

    @Test
    fun afterDeliveryTheNextAddStartsANewCollection() = runTest {
        val a = save("一")
        val b = save("二")
        val store = store()
        store.reload()
        store.collect(a)
        val first = store.currentCollection!!.id
        store.beginCollectionDelivery(first)
        store.finishCollectionDelivery(first, succeeded = true, target = "ChatGPT", detail = "done", scene = null)
        assertNull(store.currentCollection)
        // A delivered collection no longer counts.
        assertNull(store.collectedBatchNumber(a))

        assertEquals(1, store.collect(b))
        assertNotEquals(first, store.currentCollection!!.id)
        advanceUntilIdle()
    }

    @Test
    fun aCollectionNoLongerOpenIsNotContinued() = runTest {
        val a = save("一")
        val b = save("二")
        val c = save("三")
        val store = store()
        store.reload()
        store.collect(a)
        val first = store.currentCollection!!.id
        store.collect(b) // joins first
        store.removeFromCollection(b, first)
        assertEquals(1, store.collectedBatchNumber(a))
        // Detached once, never collected again (iOS seenBatchIDs).
        assertEquals(null, store.collect(b))

        store.beginCollectionDelivery(first)
        store.finishCollectionDelivery(first, succeeded = false, target = "ChatGPT", detail = "failed", scene = null)
        // A failed delivery leaves it retryable, not open: the next add starts afresh.
        assertEquals(BatchCollection.Status.RETRY, store.ledger.value.collections.single().status)
        assertEquals(1, store.collect(c))
        assertEquals(2, store.ledger.value.collections.size)
        assertEquals(listOf(c), store.currentCollection!!.batchIDs)
        advanceUntilIdle()
    }

    @Test
    fun collectEntryBatchesAreAdoptedAndNumbered() = runTest {
        val store = store()
        store.reload()
        val first = save("一", collect = true)
        assertEquals(1, store.adoptCollected(first))
        val second = save("二", collect = true)
        assertEquals(2, store.adoptCollected(second))
        assertEquals(listOf(first, second), store.currentCollection!!.batchIDs)
        // A receipt 「加入收集」 continues the same collection.
        val plain = save("三")
        assertEquals(3, store.collect(plain))
        advanceUntilIdle()
    }
}

package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.data.RelayStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Drops on the relay and on a collection's page, queued, each grant released after its copy. */
@RunWith(RobolectricTestRunner::class)
class DropReceiverTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter
    private lateinit var storeScope: CoroutineScope
    private lateinit var dropScope: CoroutineScope
    private lateinit var store: RelayStore
    private val collected = AtomicInteger()

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
        importer = UriImporter(inbox, buildVersion = "1")
        storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dropScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = RelayStore(
            inbox = inbox,
            relayFilesRoot = File(temp.root, "cache/Relay"),
            deliveriesDirectory = File(temp.root, "cache/deliveries"),
            scope = storeScope,
        )
    }

    @After
    fun tearDown() {
        dropScope.cancel()
        storeScope.cancel()
    }

    private fun receiver() = DropReceiver(
        importer = importer,
        scope = dropScope,
        reload = store::reload,
        joinCollection = store::joinCollection,
        onCollected = { collected.incrementAndGet() },
    )

    private fun readyBatches(): List<File> = inbox.ready.listFiles()?.filter { it.isDirectory }.orEmpty()

    private fun saveText(text: String): UUID =
        (importer.importBlocking(listOf(ShareItem.Text(text)), collect = false) as ImportOutcome.Saved).batchId

    /** A file stream; [onRead] runs before each chunk so a test can hold or slow the copy. */
    private class FakeStream(
        private val name: String,
        private val bytes: ByteArray,
        private val onRead: () -> Unit = {},
    ) : ShareItem.Stream {
        var closed = false
        override val mimeType: String = "image/jpeg"
        override val loadStrategy: LoadStrategy = LoadStrategy.FILE_REPRESENTATION
        override fun displayName(): String = name
        override fun open(): InputStream = object : InputStream() {
            private var position = 0
            override fun read(): Int {
                onRead()
                return if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                onRead()
                if (position >= bytes.size) return -1
                val count = minOf(len, bytes.size - position, 1024)
                System.arraycopy(bytes, position, b, off, count)
                position += count
                return count
            }

            override fun close() {
                closed = true
            }
        }
    }

    @Test
    fun aDropOnTheRelayIsANewBatch() = runBlocking {
        store.reload()
        val receiver = receiver()
        val releases = AtomicInteger()
        receiver.drop(listOf(ShareItem.Text("拖进来的一段话")), { releases.incrementAndGet() }, DropDestination.Relay).join()

        val result = withTimeout(5_000) { receiver.events.first() } as DropResult.Saved
        assertEquals(DropDestination.Relay, result.destination)
        assertNull(result.collectedBatchNumber)
        assertFalse(result.notJoined)
        assertEquals(1, releases.get())
        assertEquals(listOf(result.receipt.batchId), store.entries.value.map { it.id })
        assertTrue(store.ledger.value.collections.isEmpty())
        assertEquals(0, collected.get())
        assertEquals(0, receiver.pending.value)
    }

    @Test
    fun aDropOnTheOpenCollectionJoinsIt() = runBlocking {
        val first = saveText("第一批")
        store.reload()
        assertEquals(1, store.collect(first))
        val collection = store.currentCollection!!.id

        val receiver = receiver()
        receiver.drop(listOf(ShareItem.Text("第二批")), null, DropDestination.Collection(collection)).join()

        val result = withTimeout(5_000) { receiver.events.first() } as DropResult.Saved
        assertEquals(2, result.collectedBatchNumber)
        assertEquals(listOf(first, result.receipt.batchId), store.currentCollection!!.batchIDs)
        assertEquals(1, collected.get())
        assertTrue(store.entry(result.receipt.batchId)!!.isCollecting)
    }

    @Test
    fun aDropOnAParkedCollectionReopensItAndJoins() = runBlocking {
        val a = saveText("甲")
        val b = saveText("乙")
        store.reload()
        store.collect(a)
        val parked = store.currentCollection!!.id
        // A failed delivery leaves the collection waiting for a retry, with none open.
        store.beginCollectionDelivery(parked)
        store.finishCollectionDelivery(parked, succeeded = false, target = "ChatGPT", detail = "x", scene = null)
        store.collect(b)
        val other = store.currentCollection!!.id
        assertNotEquals(parked, other)

        val receiver = receiver()
        receiver.drop(listOf(ShareItem.Text("丙")), null, DropDestination.Collection(parked)).join()

        val result = withTimeout(5_000) { receiver.events.first() } as DropResult.Saved
        assertEquals(2, result.collectedBatchNumber)
        assertEquals(parked, store.currentCollection!!.id)
        assertEquals(listOf(a, result.receipt.batchId), store.currentCollection!!.batchIDs)
        val otherNow = store.ledger.value.collections.first { it.id == other }
        assertEquals(BatchCollection.Status.DRAFT, otherNow.status)
        assertEquals(listOf(b), otherNow.batchIDs)
    }

    @Test
    fun aDropOnAGoneCollectionIsStillSavedButNotJoined() = runBlocking {
        store.reload()
        val receiver = receiver()
        receiver.drop(listOf(ShareItem.Text("孤儿")), null, DropDestination.Collection(UUID.randomUUID())).join()

        val result = withTimeout(5_000) { receiver.events.first() } as DropResult.Saved
        assertTrue(result.notJoined)
        assertEquals(listOf(result.receipt.batchId), store.entries.value.map { it.id })
        assertTrue(store.ledger.value.collections.isEmpty())
        assertNull(store.lastError.value)
        assertEquals(0, collected.get())
    }

    @Test
    fun twoQuickDropsAreTwoBatchesInDropOrder() = runBlocking {
        store.reload()
        val receiver = receiver()
        val gate = CountDownLatch(1)
        val slow = FakeStream("第一张.jpg", ByteArray(8 * 1024) { 1 }) { gate.await(5, TimeUnit.SECONDS) }
        val firstJob = receiver.drop(listOf(slow), null, DropDestination.Relay)
        val secondJob = receiver.drop(listOf(ShareItem.Text("第二次拖入")), null, DropDestination.Relay)
        assertEquals(2, receiver.pending.value)
        // The second waits behind the first instead of racing it.
        Thread.sleep(100)
        assertTrue(readyBatches().isEmpty())
        gate.countDown()
        firstJob.join()
        secondJob.join()

        val results = withTimeout(5_000) { receiver.events.take(2).toList() }.map { it as DropResult.Saved }
        assertEquals(listOf("第一张.jpg"), results[0].receipt.itemNames)
        assertTrue(results[1].receipt.itemNames.single().endsWith(".txt"))
        assertNotEquals(results[0].receipt.batchId, results[1].receipt.batchId)
        assertEquals(2, readyBatches().size)
        assertEquals(2, store.entries.value.size)
        assertEquals(0, receiver.pending.value)
    }

    @Test
    fun theGrantIsReleasedOnlyAfterTheCopyIsCommitted() = runBlocking {
        store.reload()
        val receiver = receiver()
        val stream = FakeStream("图.jpg", ByteArray(200 * 1024) { 7 })
        val seenAtRelease = CopyOnWriteArrayList<Int>()
        var closedAtRelease = false
        receiver.drop(
            listOf(stream),
            { seenAtRelease += readyBatches().size; closedAtRelease = stream.closed },
            DropDestination.Relay,
        ).join()

        assertEquals(listOf(1), seenAtRelease.toList())
        assertTrue(closedAtRelease)
        val saved = withTimeout(5_000) { receiver.events.first() } as DropResult.Saved
        assertEquals(200L * 1024, saved.receipt.byteCount)
    }

    @Test
    fun destroyingTheActivityCancelsTheCopyDiscardsStagingThenReleases() = runBlocking {
        val receiver = receiver()
        val copying = CountDownLatch(1)
        val stream = FakeStream("大文件.jpg", ByteArray(4 * 1024 * 1024) { 3 }) {
            copying.countDown()
            Thread.sleep(2)
        }
        val released = CountDownLatch(1)
        var stagingAtRelease = -1
        val job = receiver.drop(
            listOf(stream),
            {
                stagingAtRelease = inbox.staging.listFiles()?.size ?: 0
                released.countDown()
            },
            DropDestination.Relay,
        )
        assertTrue(copying.await(5, TimeUnit.SECONDS))
        dropScope.cancel()
        job.join()

        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertEquals(0, stagingAtRelease)
        assertTrue(readyBatches().isEmpty())
        assertTrue(stream.closed)
    }

    @Test
    fun anEmptyDropIsRefusedAndStillReleased() = runBlocking {
        val receiver = receiver()
        val releases = AtomicInteger()
        receiver.drop(emptyList(), { releases.incrementAndGet() }, DropDestination.Relay).join()
        val result = withTimeout(5_000) { receiver.events.first() } as DropResult.Failed
        assertEquals(ReceiveFailure.EmptyShare, result.failure)
        assertEquals(1, releases.get())
        assertTrue(readyBatches().isEmpty())
    }
}

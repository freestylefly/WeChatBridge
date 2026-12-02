package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.inbox.BatchManifest
import com.xiangming.wechatbridge.core.inbox.BatchStaging
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.core.inbox.ManifestItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.RelayFiles
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.receive.CollectMarker
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RelayStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private lateinit var relayRoot: File
    private lateinit var deliveries: File
    private val now: Instant = Instant.now()
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
        relayRoot = File(temp.root, "cache/Relay")
        deliveries = File(temp.root, "cache/deliveries")
    }

    private fun TestScope.store(): RelayStore = RelayStore(
        inbox = inbox,
        relayFilesRoot = relayRoot,
        deliveriesDirectory = deliveries,
        // The test scope itself, so advanceUntilIdle drains the store's launches (it skips backgroundScope).
        scope = this,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = clock,
    )

    // MARK: loading

    @Test
    fun twoImportsGiveTwoEntriesWithSummaries() = runTest {
        val importer = UriImporter(inbox, buildVersion = "1", zone = ZoneId.of("Asia/Shanghai"))
        val chat = importer.importBlocking(listOf(ZipStream(fixture("group-a.zip"))), collect = false) as ImportOutcome.Saved
        importer.importBlocking(listOf(ShareItem.Text("第一行标题\n第二行")), collect = false) as ImportOutcome.Saved

        val store = store()
        store.refresh()
        advanceUntilIdle()

        val entries = store.entries.value
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.summary != null })
        assertTrue(entries.all { it.delivery == DeliveryStatus.PENDING && !it.isCollecting })
        val chatEntry = store.entry(chat.batchId)!!
        assertEquals(RelaySummary.Kind.CHAT, chatEntry.summary!!.kind)
        assertEquals(chat.records.size, chatEntry.summary!!.messageCount)
        // Cached beside the batch, as on iOS; the archive was unpacked under cacheDir/Relay.
        assertTrue(File(chatEntry.batch.directory, RelaySummary.CACHE_FILE_NAME).isFile)
        assertEquals(relayRoot, RelayFiles.root)
        assertTrue(RelayFiles.directory(chat.batchId).isDirectory)
    }

    @Test
    fun receiverRefreshPicksUpANewBatch() = runTest {
        val store = store()
        store.refresh()
        advanceUntilIdle()
        assertEquals(0, store.entries.value.size)

        makeBatch(now)
        store.refresh()
        advanceUntilIdle()
        assertEquals(1, store.entries.value.size)
    }

    @Test
    fun collectMarkedBatchesJoinTheOpenCollectionOldestFirst() = runTest {
        val first = makeBatch(now.minusSeconds(60), collect = true)
        val plain = makeBatch(now.minusSeconds(30))
        val store = store()
        store.reload()

        assertEquals(listOf(first), store.ledger.value.current!!.batchIDs)
        assertTrue(store.entry(first)!!.isCollecting)
        assertFalse(store.entry(plain)!!.isCollecting)
        assertEquals(1, store.collections.value.size)
    }

    // MARK: deleting

    @Test
    fun undoRestoresAndTheBatchSurvivesTheWindow() = runTest {
        val a = makeBatch(now.minusSeconds(10))
        makeBatch(now)
        val store = store()
        store.reload()

        store.delete(setOf(a))
        runCurrent()
        assertEquals(1, store.entries.value.size)
        assertEquals(setOf(a), store.pendingDeletion.value)

        store.undoDeletion()
        assertEquals(2, store.entries.value.size)
        advanceTimeBy(10_000)
        advanceUntilIdle()
        assertTrue(batchDirectory(a).isDirectory)
        assertEquals(2, store.entries.value.size)
    }

    @Test
    fun deletionCommitsAfterFiveSeconds() = runTest {
        val a = makeBatch(now.minusSeconds(10))
        makeBatch(now)
        val store = store()
        store.reload()
        store.addToCollection(a)

        store.delete(setOf(a))
        advanceTimeBy(4_999)
        runCurrent()
        assertTrue(batchDirectory(a).isDirectory)

        advanceTimeBy(2)
        advanceUntilIdle()
        assertFalse(batchDirectory(a).exists())
        assertEquals(1, store.entries.value.size)
        assertTrue(store.pendingDeletion.value.isEmpty())
        // Detached from its collection too.
        assertTrue(store.ledger.value.collections.none { a in it.batchIDs })
    }

    @Test
    fun aSecondDeleteRestartsTheWindowAndCommitsBoth() = runTest {
        val a = makeBatch(now.minusSeconds(10))
        val b = makeBatch(now)
        val store = store()
        store.reload()

        store.delete(setOf(a))
        advanceTimeBy(3_000)
        store.delete(setOf(b))
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(batchDirectory(a).isDirectory)
        advanceUntilIdle()
        assertFalse(batchDirectory(a).exists())
        assertFalse(batchDirectory(b).exists())
    }

    // MARK: retention

    @Test
    fun pruneRemovesOldHistoryButKeepsCollectingBatchesAndCleansDebris() = runTest {
        val old = makeBatch(now.minus(Duration.ofDays(10)))
        val oldCollected = makeBatch(now.minus(Duration.ofDays(10)))
        val oldMarked = makeBatch(now.minus(Duration.ofDays(10)), collect = true)
        val recent = makeBatch(now.minus(Duration.ofDays(1)))

        val store = store()
        store.reload()
        store.addToCollection(oldCollected)
        // Delivered history is what retention ages out; mark all four so only the ledger protects.
        store.markDelivered(listOf(old, oldCollected, oldMarked, recent), targetName = "ChatGPT", detail = null)

        val staleStaging = File(inbox.staging, UUID.randomUUID().toString().uppercase()).apply { mkdirs() }
        File(staleStaging, "part").apply { writeText("x"); setLastModified(now.minus(Duration.ofHours(2)).toEpochMilli()) }
        staleStaging.setLastModified(now.minus(Duration.ofHours(2)).toEpochMilli())
        val orphanCache = File(relayRoot, UUID.randomUUID().toString().uppercase()).apply { mkdirs() }
        val oldDelivery = File(deliveries, "old").apply { mkdirs() }
        File(oldDelivery, "a.zip").apply { writeText("x"); setLastModified(now.minus(Duration.ofHours(2)).toEpochMilli()) }
        oldDelivery.setLastModified(now.minus(Duration.ofHours(2)).toEpochMilli())
        val freshDelivery = File(deliveries, "fresh").apply { mkdirs() }
        File(freshDelivery, "a.zip").writeText("x")

        store.pruneHistory(retentionDays = 7)
        advanceUntilIdle()

        assertFalse(batchDirectory(old).exists())
        assertTrue(batchDirectory(oldCollected).isDirectory)
        assertTrue(batchDirectory(oldMarked).isDirectory)
        assertTrue(batchDirectory(recent).isDirectory)
        assertEquals(setOf(oldCollected, oldMarked, recent), store.entries.value.map { it.id }.toSet())
        assertFalse(staleStaging.exists())
        assertFalse(orphanCache.exists())
        assertFalse(oldDelivery.exists())
        assertTrue(freshDelivery.exists())
    }

    @Test
    fun zeroRetentionKeepsEverything() = runTest {
        val old = makeBatch(now.minus(Duration.ofDays(400)))
        val store = store()
        store.reload()
        store.markDelivered(listOf(old), targetName = "Claude", detail = null)
        store.pruneHistory(retentionDays = 0)
        assertTrue(batchDirectory(old).isDirectory)
    }

    @Test
    fun startLoadsThenPrunes() = runTest {
        val old = makeBatch(now.minus(Duration.ofDays(10)), action = ShareAction.CLIPBOARD)
        val store = store()
        store.start { 7 }
        advanceUntilIdle()
        assertFalse(batchDirectory(old).exists())
        assertTrue(store.entries.value.isEmpty())
    }

    // MARK: process death

    @Test
    fun stateSurvivesRecreatingTheStore() = runTest {
        val delivered = makeBatch(now.minusSeconds(30))
        val collected = makeBatch(now.minusSeconds(20))
        val deleted = makeBatch(now.minusSeconds(10))
        val first = store()
        first.reload()
        advanceUntilIdle()
        first.markDelivered(listOf(delivered), targetName = "Claude", detail = "ok", chatName = "群A", sceneId = "s", sceneName = "场景")
        first.addToCollection(collected)
        first.delete(setOf(deleted))
        first.commitDeletion()

        // A new process: nothing in memory, only the files.
        val second = store()
        second.reload()

        val entries = second.entries.value
        assertEquals(listOf(collected, delivered), entries.map { it.id })
        assertTrue(entries.all { it.summary != null }) // read from relay-cache.json, not re-parsed
        val d = second.entry(delivered)!!
        assertEquals(DeliveryStatus.DELIVERED, d.delivery)
        assertEquals("Claude", d.batch.targetName)
        assertEquals("群A", d.batch.chatName)
        assertEquals("场景", d.batch.sceneName)
        assertTrue(second.entry(collected)!!.isCollecting)
        assertNull(second.entry(deleted))
    }

    @Test
    fun uncommittedDeletionIsNotLostSilentlyButNotDoneEither() = runTest {
        val a = makeBatch(now)
        val first = store()
        first.reload()
        first.delete(setOf(a))
        runCurrent()
        // Killed inside the undo window, before ON_STOP flushed: the batch is still there.
        val second = store()
        second.reload()
        assertNotNull(second.entry(a))
    }

    @Test
    fun collectionDeliveryRoundTrip() = runTest {
        val a = makeBatch(now.minusSeconds(20))
        val b = makeBatch(now.minusSeconds(10))
        val store = store()
        store.reload()
        advanceUntilIdle()
        store.addToCollection(a)
        store.addToCollection(b)
        val collection = store.collections.value.single()
        assertEquals(listOf(a, b), store.orderedBatchIds(collection))
        assertEquals(b, store.lastBatch(collection)!!.id)
        assertEquals(collection.id, store.collectionContaining(a)!!.id)

        assertEquals(listOf(a, b), store.beginCollectionDelivery(collection.id))
        store.finishCollectionDelivery(collection.id, succeeded = true, target = "ChatGPT", detail = "done", scene = null)
        assertTrue(store.collections.value.isEmpty())
        assertNull(store.collectionContaining(a))
        assertFalse(store.entry(a)!!.isCollecting)
    }

    // MARK: helpers

    private fun batchDirectory(id: UUID) = File(inbox.ready, id.toString().uppercase())

    private fun makeBatch(
        createdAt: Instant,
        collect: Boolean = false,
        action: ShareAction = ShareAction.COLLECT,
    ): UUID {
        val staging = BatchStaging.create(inbox)
        val itemId = UUID.randomUUID()
        val name = "note.txt"
        val file = staging.destination(itemId, name)
        file.writeText("正文 $createdAt")
        if (collect) CollectMarker.mark(staging.directory)
        val manifest = BatchManifest(
            batchId = staging.batchId,
            createdAt = createdAt,
            items = listOf(
                ManifestItem(
                    id = itemId,
                    displayName = name,
                    relativePath = staging.relativePath(itemId, name),
                    contentType = "text/plain",
                    byteCount = file.length(),
                    itemIndex = 0,
                    attachmentIndex = 0,
                    loadStrategy = LoadStrategy.FILE_REPRESENTATION,
                )
            ),
            action = action,
        )
        staging.commit(manifest, diagnostics = null, intent = null, inbox = inbox)
        return staging.batchId
    }

    private class ZipStream(private val file: File) : ShareItem.Stream {
        override val mimeType: String = "application/zip"
        override val loadStrategy: LoadStrategy = LoadStrategy.FILE_REPRESENTATION
        override fun displayName(): String = "聊天记录.zip"
        override fun open(): InputStream = ByteArrayInputStream(file.readBytes())
    }

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }
}

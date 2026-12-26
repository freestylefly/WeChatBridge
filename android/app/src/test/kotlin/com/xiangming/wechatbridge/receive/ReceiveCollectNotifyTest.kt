package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.core.inbox.Inbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The receiver tells the notification when a batch joined the collection, and only then. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveCollectNotifyTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var importer: UriImporter

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        importer = UriImporter(Inbox(File(temp.root, "inbox")))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun ReceiveViewModel.awaitSaved(): ReceiptUiState.Saved = runBlocking {
        withTimeout(5_000) { state.first { it is ReceiptUiState.Saved } } as ReceiptUiState.Saved
    }

    private fun vm(notified: MutableList<Unit>, number: Int? = 3) = ReceiveViewModel(
        importer = importer,
        adoptCollected = { number },
        addToCollection = { number },
        onCollected = { notified += Unit },
    )

    @Test
    fun collectEntryUpdatesTheNotification() {
        val notified = mutableListOf<Unit>()
        val vm = vm(notified)
        vm.start(collect = true) { listOf(ShareItem.Text("一")) }
        assertEquals(3, vm.awaitSaved().collectedBatchNumber)
        assertEquals(1, notified.size)
    }

    @Test
    fun plainSaveDoesNotUntilAddedToTheCollection() {
        val notified = mutableListOf<Unit>()
        val vm = vm(notified)
        vm.start(collect = false) { listOf(ShareItem.Text("一")) }
        vm.awaitSaved()
        assertEquals(0, notified.size)
        vm.addToCollection()
        runBlocking { withTimeout(5_000) { vm.state.first { (it as? ReceiptUiState.Saved)?.collectedBatchNumber != null } } }
        assertEquals(1, notified.size)
    }

    @Test
    fun notAdoptedMeansNoNotification() {
        val notified = mutableListOf<Unit>()
        val vm = vm(notified, number = null)
        vm.start(collect = true) { listOf(ShareItem.Text("一")) }
        vm.awaitSaved()
        assertEquals(0, notified.size)
    }
}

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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ReceiveViewModelTest {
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

    private fun ReceiveViewModel.saved(): ReceiptUiState.Saved = runBlocking {
        withTimeout(5_000) { state.first { it is ReceiptUiState.Saved || it is ReceiptUiState.NotSaved } } as ReceiptUiState.Saved
    }

    private fun receiveViewModel(
        refreshed: MutableList<Unit> = mutableListOf(),
        added: MutableList<UUID> = mutableListOf(),
        lastTarget: String? = "chatgpt",
    ) = ReceiveViewModel(
        importer = importer,
        onSaved = { refreshed += Unit },
        adoptCollected = { 4 },
        addToCollection = { added += it; 2 },
        lastTarget = { lastTarget },
    )

    @Test
    fun plainSaveOffersTheLastTargetAndCollectsOnRequest() {
        val refreshed = mutableListOf<Unit>()
        val added = mutableListOf<UUID>()
        val vm = receiveViewModel(refreshed, added)
        vm.start(collect = false) { listOf(ShareItem.Text("一段话")) }
        val saved = vm.saved()
        assertEquals(1, refreshed.size)
        assertEquals("chatgpt", saved.lastTargetId)
        assertNull(saved.collectedBatchNumber)
        assertEquals(DeliverLaunch(listOf(saved.batchId.toString().uppercase()), "chatgpt"), vm.deliverLaunch())

        vm.addToCollection()
        val collected = runBlocking { withTimeout(5_000) { vm.state.first { (it as ReceiptUiState.Saved).collectedBatchNumber != null } } }
        assertEquals(2, (collected as ReceiptUiState.Saved).collectedBatchNumber)
        assertEquals(listOf(saved.batchId), added)
        // Once only.
        vm.addToCollection()
        assertEquals(1, added.size)
    }

    @Test
    fun noLastTargetHidesQuickDelivery() {
        val vm = receiveViewModel(lastTarget = null)
        vm.start(collect = false) { listOf(ShareItem.Text("一段话")) }
        assertNull(vm.saved().lastTargetId)
        assertNull(vm.deliverLaunch())
    }

    @Test
    fun collectEntryShowsItsBatchNumberAndNoQuickDelivery() {
        val refreshed = mutableListOf<Unit>()
        val vm = receiveViewModel(refreshed)
        vm.start(collect = true) { listOf(ShareItem.Text("一段话")) }
        val saved = vm.saved()
        assertEquals(4, saved.collectedBatchNumber)
        assertNull(saved.lastTargetId)
        assertNull(vm.deliverLaunch())
        // adoptCollected reloads the store itself.
        assertEquals(0, refreshed.size)
    }
}

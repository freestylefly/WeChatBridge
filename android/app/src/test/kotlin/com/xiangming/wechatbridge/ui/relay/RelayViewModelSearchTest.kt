package com.xiangming.wechatbridge.ui.relay

import android.os.Looper
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * The keyword against the real relay: what [RelayViewModel.setQuery] does to the state the list
 * shows, on its own and together with the filter tabs and the multi-selection.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelayViewModelSearchTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val clock: Clock = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC)
    private val viewModels = mutableListOf<RelayViewModel>()
    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
        importer = UriImporter(inbox, buildVersion = "1")
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
    }

    @Test
    fun keywordNarrowsByTitleOrPreviewInEitherCase() = runTest {
        val rig = relay("周报汇总\n下周五上线发布", "Project Notes\nAction items", "旅行清单\n护照")
        val state = rig.viewModel.state
        assertEquals(3, state.value.totalCount)
        assertEquals("", state.value.query)

        type(rig, "notes")
        assertEquals(listOf("Project Notes"), titles(rig))
        assertEquals("notes", state.value.query)

        type(rig, "NOTES")
        assertEquals(listOf("Project Notes"), titles(rig))

        // A preview line, not a title.
        type(rig, "上线")
        assertEquals(listOf("周报汇总"), titles(rig))

        type(rig, "不存在的关键词")
        assertTrue(titles(rig).isEmpty())
        // The relay still holds everything: this is the search's empty state, not the relay's.
        assertEquals(3, state.value.totalCount)
        assertFalse(state.value.isEmpty)

        type(rig, "   ")
        assertEquals(3, titles(rig).size)
    }

    @Test
    fun aBatchArrivingUnderAKeywordShowsOnlyIfItMatches() = runTest {
        val rig = relay("周报汇总\n第一批")
        type(rig, "周报")
        assertEquals(listOf("周报汇总"), titles(rig))

        val unrelated = save("会议纪要\n不相关")
        val matching = save("周报复盘\n第二批")
        rig.store.reload()
        drain()
        withTimeout(15_000) {
            rig.store.entries.first { list -> listOf(unrelated, matching).all { id -> list.any { it.id == id && it.summary != null } } }
        }
        drain()

        assertEquals(3, rig.viewModel.state.value.totalCount)
        assertEquals(setOf("周报复盘", "周报汇总"), titles(rig).toSet())
    }

    @Test
    fun keywordStacksWithTheFilterTabs() = runTest {
        val rig = relay("周报汇总", "周报复盘", "会议纪要")
        type(rig, "周报")
        assertEquals(2, titles(rig).size)

        // 「收集中」 has nothing here; the keyword waits unchanged behind it.
        tab(rig, RelayFilter.COLLECTING)
        assertTrue(titles(rig).isEmpty())
        assertEquals(RelayFilter.COLLECTING, rig.viewModel.state.value.filter)
        assertEquals("周报", rig.viewModel.state.value.query)

        tab(rig, RelayFilter.ALL)
        assertEquals(2, titles(rig).size)
    }

    @Test
    fun selectAllTakesTheMatchesAndTheSelectionOutlivesTheKeyword() = runTest {
        val rig = relay("周报汇总", "周报复盘", "会议纪要")
        type(rig, "周报")
        val matches = rig.viewModel.state.value.entries.map { it.id }.toSet()
        assertEquals(2, matches.size)
        rig.viewModel.selectAll()
        assertEquals(matches, rig.viewModel.state.value.selection)
        assertTrue(rig.viewModel.state.value.selecting)

        // Another keyword hides the picked cards; they stay picked, as the bar's count says.
        type(rig, "会议")
        assertEquals(listOf("会议纪要"), titles(rig))
        assertEquals(matches, rig.viewModel.state.value.selection)

        // 「全选」 replaces the selection with what is on screen: under a keyword, the matches only.
        val visible = rig.viewModel.state.value.entries.map { it.id }.toSet()
        rig.viewModel.selectAll()
        drain()
        assertEquals(visible, rig.viewModel.state.value.selection)

        // Switching tabs is still the one thing that drops a selection, keyword or not.
        tab(rig, RelayFilter.UNDELIVERED)
        assertTrue(rig.viewModel.state.value.selection.isEmpty())
    }

    // region Helpers

    private class Rig(val store: RelayStore, val viewModel: RelayViewModel)

    /** Imports each text as its own batch (first line: title, rest: preview) and starts showing the list. */
    private suspend fun TestScope.relay(vararg texts: String): Rig {
        val ids = texts.map { save(it) }
        val store = RelayStore(
            inbox = inbox,
            relayFilesRoot = File(temp.root, "cache/Relay"),
            deliveriesDirectory = File(temp.root, "cache/deliveries"),
            scope = this,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = clock,
        )
        store.reload()
        drain()
        withTimeout(15_000) {
            store.entries.first { list -> ids.all { id -> list.any { it.id == id && it.summary != null } } }
        }
        drain()

        val viewModel = RelayViewModel(store, importer, this).also { viewModels += it }
        // The list is only built while someone is looking.
        backgroundScope.launch { viewModel.state.collect { } }
        drain()
        return Rig(store, viewModel)
    }

    /** The view model folds on the main dispatcher: type, then let the main looper deliver. */
    private fun TestScope.type(rig: Rig, keyword: String) {
        rig.viewModel.setQuery(keyword)
        drain()
    }

    private fun TestScope.tab(rig: Rig, filter: RelayFilter) {
        rig.viewModel.setFilter(filter)
        drain()
    }

    private fun save(text: String): UUID =
        (importer.importBlocking(listOf(ShareItem.Text(text)), collect = false) as ImportOutcome.Saved).batchId

    /** The store's work on the test scheduler, then what it published, on main. */
    private fun TestScope.drain() {
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun titles(rig: Rig): List<String> = rig.viewModel.state.value.entries.mapNotNull { it.summary?.title }

    // endregion
}

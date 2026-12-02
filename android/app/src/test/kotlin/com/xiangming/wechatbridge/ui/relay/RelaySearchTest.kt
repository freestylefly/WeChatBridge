package com.xiangming.wechatbridge.ui.relay

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareSource
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** 中转站关键词实时搜索：纯过滤规则 + RelayViewModel 接线 + 搜索界面组合。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RelaySearchTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var inbox: Inbox
    private lateinit var importer: UriImporter
    private val clock: Clock = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        inbox = Inbox(File(temp.root, "files/inbox"))
        importer = UriImporter(inbox, buildVersion = "1")
    }

    private fun entry(
        title: String,
        preview: List<String> = emptyList(),
        source: String = ShareSource.WECHAT,
        delivered: Boolean = false,
        collecting: Boolean = false,
    ): RelayEntry = previewEntry(
        summary = RelaySummary(
            title = title,
            preview = preview,
            kind = RelaySummary.Kind.TEXT,
            source = source,
        ),
        targetName = "Claude",
        delivered = delivered,
        collecting = collecting,
    )

    private fun state(
        entries: List<RelayEntry>,
        collections: List<BatchCollection> = emptyList(),
        filter: RelayFilter = RelayFilter.ALL,
        query: String = "",
        selection: Set<UUID> = emptySet(),
    ) = buildRelayState(entries, collections, filter, selection, importing = false, query = query)

    // region 纯过滤规则

    @Test
    fun blankQueryKeepsEverything() {
        val entries = listOf(entry("周报汇总"), entry("购物清单"))
        for (q in listOf("", "   ")) {
            val result = state(entries, query = q)
            assertEquals(2, result.entries.size)
            assertEquals(q, result.query)
        }
    }

    @Test
    fun titleMatchIgnoresCase() {
        val entries = listOf(entry("Project Notes"), entry("购物清单"))
        assertEquals(1, state(entries, query = "project").entries.size)
        assertEquals("Project Notes", state(entries, query = "PROJECT").entries.single().summary?.title)
    }

    @Test
    fun previewMatch() {
        val entries = listOf(entry("周报汇总", preview = listOf("下周五上线发布")), entry("购物清单"))
        assertEquals(1, state(entries, query = "上线").entries.size)
    }

    @Test
    fun sourceMatch() {
        val entries = listOf(entry("甲", source = "GitHub"), entry("乙", source = ShareSource.WECHAT))
        val hits = state(entries, query = "github").entries
        assertEquals(1, hits.size)
        assertEquals("甲", hits.single().summary?.title)
    }

    @Test
    fun queryIsTrimmedAndNoMatchHidesEverything() {
        val entries = listOf(entry("周报汇总"))
        assertEquals(1, state(entries, query = "  周报  ").entries.size)
        val miss = state(entries, query = "不存在的关键词")
        assertTrue(miss.entries.isEmpty())
        assertTrue(miss.collections.isEmpty())
        // 库里确实有内容，只是被搜索词挡掉：空状态文案由此区分。
        assertEquals(1, miss.totalCount)
        assertFalse(miss.isEmpty)
    }

    @Test
    fun searchStacksWithUndeliveredFilter() {
        val entries = listOf(
            entry("周报汇总", delivered = true),
            entry("周报复盘", delivered = false),
        )
        val result = state(entries, filter = RelayFilter.UNDELIVERED, query = "周报")
        assertEquals(listOf("周报复盘"), result.entries.map { it.summary?.title })
        assertTrue(result.collections.isEmpty())
    }

    @Test
    fun searchStacksWithCollectingFilter() {
        val entries = listOf(
            entry("周报第一批", collecting = true),
            entry("周报第二批", collecting = false),
        )
        val result = state(entries, filter = RelayFilter.COLLECTING, query = "周报")
        assertEquals(listOf("周报第一批"), result.entries.map { it.summary?.title })
    }

    @Test
    fun collectionsMatchByName() {
        val weekly = entry("批次一")
        val shopping = entry("批次二")
        val collections = listOf(
            BatchCollection(id = UUID.randomUUID(), name = "周会记录", batchIDs = listOf(weekly.id)),
            BatchCollection(id = UUID.randomUUID(), name = "购物清单", batchIDs = listOf(shopping.id)),
        )
        val all = state(listOf(weekly, shopping), collections)
        assertEquals(2, all.collections.size)

        val hit = state(listOf(weekly, shopping), collections, query = "周会")
        assertEquals(listOf("周会记录"), hit.collections.map { it.collection.name })
        // 收集卡按名字匹配；批次卡仍按各自的标题/预览/来源匹配，「批次一/二」不含「周会」故收起。
        assertTrue(hit.entries.isEmpty())

        val miss = state(listOf(weekly, shopping), collections, query = "投影")
        assertTrue(miss.collections.isEmpty())
        assertTrue(miss.entries.isEmpty())
    }

    @Test
    fun selectionOfVisibleEntrySurvivesSearch() {
        val chat = entry("产品讨论群")
        val link = entry("分享的链接")
        val result = state(listOf(chat, link), query = "产品", selection = setOf(chat.id, link.id))
        // 选择集按全量条目保留：被搜索词挡掉的已选项仍计入多选底栏。
        assertEquals(setOf(chat.id, link.id), result.selection)
    }

    // endregion

    // region RelayViewModel 实时搜索

    @Test
    fun viewModelQueryFiltersLiveEntries() = runTest {
        save("周报汇总\n下周五上线")
        save("购物清单\n牛奶和鸡蛋")
        val store = store()
        store.reload()
        advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        val viewModel = RelayViewModel(store, importer, this)
        val seen = mutableListOf<RelayUiState>()
        val job = launch { viewModel.state.collect { seen += it } }
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(2, viewModel.state.value.entries.size)

        viewModel.setQuery("周报")
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(listOf("周报汇总"), viewModel.state.value.entries.map { it.summary?.title })
        assertTrue(seen.any { it.query == "周报" && it.entries.size == 1 })

        viewModel.setQuery("")
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(2, viewModel.state.value.entries.size)
        job.cancel()
    }

    private fun TestScope.store(): RelayStore = RelayStore(
        inbox = inbox,
        relayFilesRoot = File(temp.root, "cache/Relay"),
        deliveriesDirectory = File(temp.root, "cache/deliveries"),
        scope = this,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = clock,
    )

    private fun save(text: String): UUID =
        (importer.importBlocking(listOf(ShareItem.Text(text)), collect = false) as ImportOutcome.Saved).batchId

    // endregion

    // region 界面组合

    @Test
    fun searchEmptyStateComposes() {
        val activity = compose {
            RelayContent(
                state = RelayUiState(totalCount = 2, query = "不存在的关键词"),
                snackbarHostState = remember { SnackbarHostState() },
                onFilter = {},
                onQueryChange = {},
                onOpenEntry = {},
                onToggle = {},
                onSelectAll = {},
                onClearSelection = {},
                onDeliverSelected = {},
                onDeleteSelected = {},
                onOpenCollection = {},
                onDeliverCollection = {},
                onOpenScenes = {},
                onOpenSettings = {},
                onImportFiles = {},
                onImportClipboard = {},
            )
        }
        // 组合不崩溃即通过；空状态文案由 MissingTranslation 与字符串资源保证。
        assertTrue(activity.resources.getString(R.string.relay_search_empty_title).isNotEmpty())
    }

    @Test
    fun searchBarComposesWithQueryAndClearAction() {
        compose {
            WeChatBridgeTheme {
                RelaySearchBar(query = "周报", onQueryChange = {}, onCollapse = {})
            }
        }
    }

    private fun compose(content: @Composable () -> Unit): ComponentActivity {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { WeChatBridgeTheme { content() } }
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    // endregion
}

package com.xiangming.wechatbridge.ui.relay

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * The search bar as it behaves on screen: the icon opens it, typing narrows the list at once, the
 * cross clears, 「收起」 folds it back, and the selection bar borrows the top only while it lasts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RelaySearchBarTest {
    @get:Rule
    val compose = createComposeRule()

    private val chat = previewEntry(previewChat)
    private val files = previewEntry(previewFiles, itemNames = listOf("报告.pdf", "截图.png"), collecting = true)
    private val entries = listOf(chat, files)

    private var typed = mutableListOf<String>()

    /**
     * The screen with the keyword and the selection hoisted, as [RelayViewModel] holds them,
     * driven only through the callbacks the screen calls.
     */
    private fun show(searchLabel: String = "搜索") {
        compose.setContent {
            // Hoisted, as the view model holds them: remembered, so typing is not reset by the
            // recomposition it causes.
            var query by remember { mutableStateOf("") }
            var selection by remember { mutableStateOf(emptySet<UUID>()) }
            val shown = entries.filter { it.matchesQuery(query) }
            WeChatBridgeTheme {
                RelayContent(
                    state = RelayUiState(
                        query = query,
                        entries = shown,
                        totalCount = entries.size,
                        selection = selection,
                    ),
                    snackbarHostState = SnackbarHostState(),
                    onFilter = {},
                    onQueryChange = {
                        query = it
                        typed += it
                    },
                    onOpenEntry = {},
                    onToggle = { selection = if (it in selection) selection - it else selection + it },
                    onSelectAll = {},
                    onClearSelection = { selection = emptySet() },
                    onDeliverSelected = {},
                    onDeleteSelected = {},
                    onOpenCollection = {},
                    onDeliverCollection = {},
                    onImportFiles = {},
                    onImportClipboard = {},
                )
            }
        }
        compose.onNodeWithContentDescription(searchLabel).performClick()
        compose.waitForIdle()
    }

    private fun type(text: String) {
        compose.onNode(hasSetTextAction()).performTextInput(text)
        compose.waitForIdle()
    }

    @Test
    fun theIconSwapsTheTitleForTheSearchBar() {
        show()

        compose.onNodeWithText("中转站").assertDoesNotExist()
        compose.onNodeWithText("搜索标题、预览或来源").assertIsDisplayed()
        compose.onNodeWithText("收起").assertIsDisplayed()
        compose.onNodeWithText("产品讨论群").assertIsDisplayed()
        // 搜索入口一打开就收起统计卡，即使关键词还是空的。
        compose.onNodeWithText("待投递").assertDoesNotExist()
        compose.onNodeWithText("全部记录").assertDoesNotExist()
    }

    @Test
    fun typingNarrowsTheListAsYouGo() {
        show()

        type("报告")

        assertEquals(listOf("报告"), typed)
        compose.onNodeWithText("搜索标题、预览或来源").assertDoesNotExist()
        compose.onNodeWithText("产品讨论群").assertDoesNotExist()
        compose.onNodeWithText("2 个文件").assertIsDisplayed()
        // The filter tabs sit beside the keyword, not instead of it.
        compose.onNodeWithText("全部").assertIsDisplayed()
        compose.onNodeWithText("多选").assertIsDisplayed()
    }

    @Test
    fun theCrossClearsTheKeywordAndTheListIsWholeAgain() {
        show()
        type("报告")
        compose.onNodeWithText("产品讨论群").assertDoesNotExist()

        compose.onNodeWithContentDescription("清空搜索词").performClick()
        compose.waitForIdle()

        assertEquals(listOf("报告", ""), typed)
        compose.onNodeWithText("搜索标题、预览或来源").assertIsDisplayed()
        compose.onNodeWithText("产品讨论群").assertIsDisplayed()
        compose.onNodeWithText("2 个文件").assertIsDisplayed()
        // 清空词仍停留在搜索态，统计卡保持收起；退出搜索后才恢复。
        compose.onNodeWithText("待投递").assertDoesNotExist()
        // Nothing left to clear.
        compose.onAllNodesWithContentDescription("清空搜索词").assertCountEquals(0)
    }

    @Test
    fun noMatchNamesTheKeywordAndOffersToClearIt() {
        show()
        type("季度预算")

        compose.onNodeWithText("没有找到「季度预算」").assertIsDisplayed()
        // The filter's empty state, not the search's.
        compose.onNodeWithText("没有符合筛选条件的记录").assertDoesNotExist()

        compose.onNodeWithText("清空搜索词").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("没有找到「季度预算」").assertDoesNotExist()
        compose.onNodeWithText("产品讨论群").assertIsDisplayed()
    }

    @Test
    fun collapseDropsTheKeywordAndPutsTheTitleBack() {
        show()
        type("报告")

        compose.onNodeWithText("收起").performClick()
        compose.waitForIdle()

        assertEquals(listOf("报告", ""), typed)
        compose.onNodeWithText("中转站").assertIsDisplayed()
        compose.onNodeWithText("待投递").assertIsDisplayed()
        compose.onAllNodesWithText("收起").assertCountEquals(0)
    }

    @Test
    fun theSelectionBorrowsTheBarAndTheSearchIsBackAfterIt() {
        show()
        type("报告")

        // A long press on the one match starts selecting: the count bar takes the top.
        compose.onNodeWithText("2 个文件").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("已选 1 条").assertIsDisplayed()
        compose.onAllNodesWithText("收起").assertCountEquals(0)

        compose.onNodeWithContentDescription("取消多选").performClick()
        compose.waitForIdle()

        // Same keyword, same matches, the search bar again.
        compose.onNodeWithText("收起").assertIsDisplayed()
        compose.onNodeWithText("2 个文件").assertIsDisplayed()
        compose.onNodeWithText("产品讨论群").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "night")
    fun searchBarAndItsEmptyStateComposeInDark() {
        // The night qualifier brings the default locale with it: these are the values-en strings.
        show(searchLabel = "Search")
        type("季度预算")

        compose.onNodeWithText("No results for “季度预算”").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search text").assertIsDisplayed()
        compose.onNodeWithText("Collapse").assertIsDisplayed()
    }
}

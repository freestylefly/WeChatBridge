package com.xiangming.wechatbridge.ui.theme

import android.content.res.Configuration
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import com.xiangming.wechatbridge.receive.ReceiptSheet
import com.xiangming.wechatbridge.receive.ReceiptUiState
import com.xiangming.wechatbridge.ui.relay.RelayContent
import com.xiangming.wechatbridge.ui.relay.RelayUiState
import com.xiangming.wechatbridge.ui.relay.previewChat
import com.xiangming.wechatbridge.ui.relay.previewEntry
import com.xiangming.wechatbridge.ui.relay.previewFiles
import com.xiangming.wechatbridge.ui.settings.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 深色模式冒烟：主要界面在 night 配置下能组合、不崩溃，且主题确实切到深色配色。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "night")
class DarkModeSmokeTest {

    private fun compose(content: @Composable () -> Unit): ComponentActivity {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { WeChatBridgeTheme { content() } }
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    @Test
    fun nightQualifierSelectsDarkScheme() {
        var dark = false
        var background = 0L
        val activity = compose {
            val isDark = isSystemInDarkTheme()
            val bg = MaterialTheme.colorScheme.background
            SideEffect {
                dark = isDark
                background = bg.value.toLong()
            }
        }
        val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        assertEquals(Configuration.UI_MODE_NIGHT_YES, night)
        assertTrue(dark)
        assertEquals(DarkBackground.value.toLong(), background)
    }

    @Test
    fun relayListComposesInDark() {
        val chat = previewEntry(previewChat, targetName = "Claude", delivered = true)
        compose {
            RelayContent(
                state = RelayUiState(
                    entries = listOf(chat, previewEntry(previewFiles, itemNames = listOf("报告.pdf", "截图.png"))),
                    totalCount = 2,
                    selection = setOf(chat.id),
                ),
                snackbarHostState = remember { SnackbarHostState() },
                onFilter = {},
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
    }

    @Test
    fun receiptSheetComposesInDark() {
        compose { ReceiptSheet(state = ReceiptUiState.Importing(collect = false), onDone = {}) }
    }

    @Test
    fun settingsScreenComposesInDark() {
        compose { SettingsScreen(onBack = {}, onOpenScenes = {}, onOpenOnboarding = {}, onOpenTargets = {}) }
    }
}

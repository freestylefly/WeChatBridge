package com.xiangming.wechatbridge.bubble

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R

/**
 * Quick Settings tile for on-demand access to the WeChatBridge staged panel.
 *
 * Requires no extra dangerous permissions. Tapping the tile collapses the shade
 * and opens [BubblePanelWindow] directly over the foreground app (or falls back
 * gracefully to the main app when overlay permission has not been granted).
 */
class BubbleTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val triggerIntent = BubblePanelTriggerActivity.intent(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_TILE_OPEN,
                triggerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            runCatching { startActivityAndCollapse(pendingIntent) }
        } else {
            @Suppress("DEPRECATION")
            @SuppressLint("StartActivityAndCollapseDeprecated")
            runCatching { startActivityAndCollapse(triggerIntent) }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val container = (application as? App)?.container ?: return
        val stagedCount = BubbleStaging.staged(container.relayStore.entries.value).size
        val active = stagedCount > 0 || container.bubbleSettings.isEnabled
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.bubble_tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (stagedCount > 0) {
                resources.getQuantityString(R.plurals.bubble_tile_subtitle, stagedCount, stagedCount)
            } else {
                getString(R.string.bubble_tile_subtitle_empty)
            }
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_TILE_OPEN = 101

        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, BubbleTileService::class.java),
                )
            }
        }
    }
}

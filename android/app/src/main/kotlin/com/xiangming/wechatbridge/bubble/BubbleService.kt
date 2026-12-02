package com.xiangming.wechatbridge.bubble

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.MainActivity
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.deliver.PromptClipboard
import com.xiangming.wechatbridge.deliver.ShareFileProvider
import com.xiangming.wechatbridge.fill.FillAccess
import com.xiangming.wechatbridge.fill.FillAccessibilityService
import com.xiangming.wechatbridge.fill.FillMessages
import com.xiangming.wechatbridge.fill.FillOutcome
import com.xiangming.wechatbridge.receive.DeliverLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Keeps the floating bubble on screen: a foreground service (type
 * `specialUse`, quiet notification on channel `bubble`) owning two overlay
 * windows, the ball ([BubbleWindow]) and, while open, the staged list
 * ([BubblePanelWindow]).
 *
 * The count follows `RelayStore.entries`, which every save, delivery and
 * delete already republishes, so nothing else has to tell the service.
 * Started through [sync] (App start, the settings switch, the share receiver,
 * MainActivity coming to the front).
 */
class BubbleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val owner = OverlayOwner()
    private val staged = MutableStateFlow<List<RelayEntry>>(emptyList())
    private val count = MutableStateFlow(0)
    private val pulse = MutableStateFlow(0)

    /** Batches from shortly before the start count as new too: the share that started us. */
    private val startedAt: Instant = Instant.now().minusSeconds(NEW_BATCH_GRACE_SECONDS)

    private var bubble: BubbleWindow? = null
    private var panel: BubblePanelWindow? = null
    private var observing: Job? = null
    private var filling: Job? = null
    private var onDemandOnly = false

    private val container get() = (application as App).container
    private val windowManager get() = getSystemService(WindowManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        owner.create()
        // Leftovers from a build the process did not live to clean up.
        scope.launch(Dispatchers.IO) { File(cacheDir, DRAG_DIR).deleteRecursively() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always first: a service started with startForegroundService must call it, even to stop.
        goForeground()
        val settings = container.bubbleSettings
        when (intent?.action) {
            ACTION_HIDE -> {
                hideBubble()
                return START_NOT_STICKY
            }
            ACTION_OPEN_PANEL -> {
                if (!OverlayPermission.canDraw(this)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                onDemandOnly = !settings.isEnabled
                observe()
                openPanel()
                return if (onDemandOnly) START_NOT_STICKY else START_STICKY
            }
        }
        onDemandOnly = false
        if (!BubbleGate.shouldRun(settings.isEnabled, OverlayPermission.canDraw(this))) {
            stopSelf()
            return START_NOT_STICKY
        }
        observe()
        if (!syncHandleVisibility()) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun goForeground() {
        val notification = BubbleNotification.build(this, count.value)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(BubbleNotification.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(BubbleNotification.NOTIFICATION_ID, notification)
            }
        } catch (_: RuntimeException) {
            // Refused from the background (Android 12+): the overlay still shows while the process lives.
        }
    }

    /**
     * Synchronizes the slim edge handle window with [BubbleVisibility.shouldShowHandle].
     * Returns false only if the handle needed to be shown and WindowManager refused (permission revoked).
     */
    private fun syncHandleVisibility(): Boolean {
        val settings = container.bubbleSettings
        val canDraw = OverlayPermission.canDraw(this)
        val shouldShow = BubbleVisibility.shouldShowHandle(
            enabled = settings.isEnabled,
            canDrawOverlays = canDraw,
            stagedCount = count.value,
            autoHideWhenEmpty = settings.isAutoHideWhenEmpty,
            zeroOverlayMode = settings.isZeroOverlayMode,
            panelOpen = panel?.isShown == true,
        )
        if (!shouldShow) {
            if (settings.isZeroOverlayMode || !settings.isEnabled) {
                bubble?.remove()
                bubble = null
            } else {
                bubble?.setVisible(false)
            }
            return true
        }
        val existing = bubble
        if (existing != null) {
            return existing.show()
        }
        val wm = windowManager ?: return false
        val window = BubbleWindow(
            context = this,
            windowManager = wm,
            owner = owner,
            settings = settings,
            count = count,
            pulse = pulse,
            onTap = ::togglePanel,
        )
        if (!window.show()) return false
        bubble = window
        return true
    }

    private fun observe() {
        if (observing != null) return
        val store = container.relayStore
        val settings = container.bubbleSettings
        // Seed initial state synchronously so on-demand panel open sees existing items immediately.
        val initial = BubbleStaging.staged(store.entries.value)
        staged.value = initial
        count.value = initial.size
        observing = scope.launch {
            launch {
                store.entries.collect { entries ->
                    val next = BubbleStaging.staged(entries)
                    val previous = staged.value.mapTo(mutableSetOf()) { it.id }
                    val arrived = BubbleStaging.shouldPulse(previous, next, startedAt)
                    if (arrived) pulse.update { it + 1 }
                    staged.value = next
                    val countChanged = count.value != next.size
                    if (countChanged) {
                        count.value = next.size
                        bubble?.updateDescription(next.size)
                        BubbleNotification.update(this@BubbleService, next.size)
                        BubbleTileService.requestUpdate(this@BubbleService)
                    }
                    syncHandleVisibility()
                    if (arrived && next.isNotEmpty()) {
                        bubble?.showArrivalMicroPill()
                    }
                }
            }
            launch {
                settings.enabled.collect { enabled ->
                    if (!enabled && !onDemandOnly) stopSelf()
                }
            }
            launch {
                settings.autoHideWhenEmpty.collect { syncHandleVisibility() }
            }
            launch {
                settings.zeroOverlayMode.collect { syncHandleVisibility() }
            }
        }
    }

    private fun togglePanel() {
        if (panel?.isShown == true) {
            closePanel()
            return
        }
        openPanel()
    }

    private fun openPanel() {
        if (panel?.isShown == true) return
        val wm = windowManager ?: return
        val window = BubblePanelWindow(this, wm, owner, staged, actions, dragHost)
        if (window.show(container.bubbleSettings.placement)) {
            panel = window
            syncHandleVisibility()
        }
    }

    private fun closePanel(stopIfOnDemand: Boolean = true) {
        panel?.remove()
        panel = null
        bubble?.setDragging(false)
        if (stopIfOnDemand && shouldStopOnDemand(fillInProgress = filling?.isActive == true)) {
            stopSelf()
        } else {
            syncHandleVisibility()
        }
    }

    private fun shouldStopOnDemand(fillInProgress: Boolean = false): Boolean =
        BubbleVisibility.shouldStopOnDemand(
            onDemandOnly = onDemandOnly,
            enabled = container.bubbleSettings.isEnabled,
            panelOpen = panel?.isShown == true,
            fillInProgress = fillInProgress,
        )

    /** Dragging / copying a batch's text never marks it delivered: the count stays. */
    private val dragHost = object : BubbleDragHost {
        override fun build(entries: List<RelayEntry>): DragText = BubbleDragText.build(
            entries = entries,
            scenes = container.sceneStore,
            newWorkDirectory = { File(cacheDir, "$DRAG_DIR/${UUID.randomUUID()}").apply { mkdirs() } },
        )

        override fun copy(text: String): PromptClipboard.Result = container.promptClipboard.copy(text)

        override fun setBallDragging(dragging: Boolean) {
            bubble?.setDragging(dragging)
        }

        override fun media(entry: RelayEntry): BatchMedia = BubbleMedia.scan(entry)

        override fun newMediaDirectory(): File =
            ShareFileProvider.newDeliveryDir(this@BubbleService, BubbleMedia.DIRECTORY_PREFIX + UUID.randomUUID())

        override fun fillState(): FillAccess.State = FillAccess.state(this@BubbleService)
    }

    private val actions = object : BubblePanelActions {
        override fun openBatch(entry: RelayEntry) {
            open(DeliverLaunch(listOf(entry.id.toString().uppercase()), targetId = null).intent(this@BubbleService))
        }

        override fun mergeAll(staged: List<RelayEntry>) {
            val ids = BubbleStaging.mergeIds(staged)
            if (ids.isEmpty()) return
            open(DeliverLaunch(ids, targetId = null).intent(this@BubbleService))
        }

        override fun openApp() {
            open(Intent(this@BubbleService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        override fun hideBubble() = this@BubbleService.hideBubble()

        override fun dismiss() = closePanel()

        override fun fill(text: String) = this@BubbleService.fill(text)

        override fun openAccessibilitySettings() {
            closePanel()
            FillAccess.openAccessibilitySettings(this@BubbleService)
        }

        override fun openAppDetails() {
            closePanel()
            FillAccess.openAppDetails(this@BubbleService)
        }
    }

    /**
     * Closes the panel (it holds focus and covers the app), then lets the
     * accessibility service put [text] into the front app's input box. Like a
     * drag or copy, it never marks the batch delivered. No box found: the
     * panel opens again so the user can tap the box and retry.
     */
    private fun fill(text: String) {
        val service = FillAccessibilityService.running
        closePanel(stopIfOnDemand = false)
        if (service == null) {
            Toast.makeText(this, R.string.fill_failed, Toast.LENGTH_SHORT).show()
            if (shouldStopOnDemand(fillInProgress = false)) stopSelf()
            return
        }
        filling?.cancel()
        filling = scope.launch {
            val outcome = service.fill(text)
            Toast.makeText(this@BubbleService, FillMessages.toast(outcome), Toast.LENGTH_LONG).show()
            if (outcome == FillOutcome.NO_TARGET && panel == null) {
                openPanel()
            } else if (shouldStopOnDemand(fillInProgress = false)) {
                stopSelf()
            }
        }
    }

    private fun open(intent: Intent) {
        closePanel()
        runCatching { startActivity(intent) }
    }

    /** 「隐藏」 turns the setting off; the switch in 设置 turns it back on. */
    private fun hideBubble() {
        container.bubbleSettings.setEnabled(false)
        Toast.makeText(this, R.string.bubble_hidden_toast, Toast.LENGTH_SHORT).show()
        stopSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closePanel()
        bubble?.reposition()
    }

    override fun onDestroy() {
        panel?.remove()
        panel = null
        bubble?.remove()
        bubble = null
        owner.destroy()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_HIDE = "com.xiangming.wechatbridge.action.HIDE_BUBBLE"
        const val ACTION_OPEN_PANEL = "com.xiangming.wechatbridge.action.OPEN_PANEL"
        private const val NEW_BATCH_GRACE_SECONDS = 30L

        /** Scratch space under cacheDir for building drag texts; emptied after each build. */
        private const val DRAG_DIR = "bubble-drag"

        /**
         * Opens the staged panel directly over the foreground app (used by Quick Settings Tile
         * and notification action). Requires overlay permission; works even in zero-overlay mode.
         */
        fun openPanel(context: Context): Boolean {
            val app = context.applicationContext
            if (!OverlayPermission.canDraw(app)) return false
            val intent = Intent(app, BubbleService::class.java).setAction(ACTION_OPEN_PANEL)
            return try {
                ContextCompat.startForegroundService(app, intent)
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        /**
         * Starts the service when the switch is on and the overlay permission is
         * there, stops it otherwise. Returns whether it is (being) started. A
         * start refused from the background (Android 12+) returns false; the next
         * foreground call (MainActivity, the receiver) tries again.
         */
        fun sync(context: Context): Boolean {
            val app = context.applicationContext
            val settings = (app as App).container.bubbleSettings
            BubbleTileService.requestUpdate(app)
            if (!BubbleGate.shouldRun(settings.isEnabled, OverlayPermission.canDraw(app))) {
                app.stopService(Intent(app, BubbleService::class.java))
                return false
            }
            return try {
                ContextCompat.startForegroundService(app, Intent(app, BubbleService::class.java))
                true
            } catch (_: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException is an IllegalStateException.
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }
}

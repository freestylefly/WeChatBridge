package com.xiangming.wechatbridge.receive

import com.xiangming.wechatbridge.AppContainer
import com.xiangming.wechatbridge.core.deliver.QuickDeliver
import com.xiangming.wechatbridge.deliver.displayName
import com.xiangming.wechatbridge.notify.QuickDeliverNotification
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.bubble.OverlayPermission
import com.xiangming.wechatbridge.bubble.SilentReceive
import kotlinx.coroutines.delay
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.notify.CollectNotification
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Entry for 「微信流」 and 「分批收集到微信流」 (two activity-aliases, android-plan §2.1).
 *
 * Translucent, excluded from recents, in its own task affinity: it copies
 * the share into the inbox and gets out of the way. The copy runs here, not in
 * a background job, because the sender's URI grant ends with this Activity.
 *
 * With the bubble on and allowed to show ([SilentReceive]), there is no
 * receipt card: the Activity finishes as soon as the batch is in (the
 * bubble's count goes up) and only a failure says anything, as a Toast.
 *
 * Interruptions never leave a half batch: rotation keeps the [ReceiveViewModel]
 * (and its import) alive; back while importing cancels it, which discards staging.
 */
class ShareReceiverActivity : ComponentActivity() {
    private val viewModel: ReceiveViewModel by viewModels {
        viewModelFactory {
            initializer {
                val container = (application as App).container
                ReceiveViewModel(
                    importer = container.uriImporter,
                    onSaved = container.relayStore::refresh,
                    adoptCollected = container.relayStore::adoptCollected,
                    addToCollection = container.relayStore::collect,
                    lastTarget = { container.preferences.current().lastTarget },
                    onCollected = { CollectNotification.sync(application, container.relayStore) },
                    onQuickDeliver = { saved -> postQuickDeliver(container, saved) },
                )
            }
        }
    }

    /**
     * Bubble on (and allowed to show): no receipt card, back to the sender as
     * soon as the batch is in; the bubble's count is the receipt. Decided once
     * in [onCreate], before the ViewModel exists.
     */
    private var silent = false

    /** 「已存入 · 投给 X」: the receipt closes soon, the notification keeps the shortcut. */
    private suspend fun postQuickDeliver(container: AppContainer, saved: ReceiptUiState.Saved) {
        // With the bubble the shortcut is one tap on the ball; a notification per share would be noise.
        if (silent) return
        val lastId = saved.lastTargetId ?: return
        val snapshot = container.preferences.current()
        val arranged = snapshot.targets()
        val last = arranged.firstOrNull { it.id == lastId } ?: return
        QuickDeliverNotification.post(
            context = application,
            batchId = saved.batchId,
            targetId = last.id,
            targetName = last.displayName(application),
            head = saved.itemNames.firstOrNull(),
            others = QuickDeliver.targets(arranged) { it.displayName(application) },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val container = (application as App).container
        silent = SilentReceive.mode(container.bubbleSettings.isEnabled, OverlayPermission.canDraw(this)) ==
            SilentReceive.Mode.SILENT
        if (silent) {
            // Nothing to dim for: the sender stays as it is unless a long copy shows progress.
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            BubbleService.sync(this)
        }

        val collect = ShareIntents.isCollectEntry(intent)
        viewModel.start(collect) { ShareIntents.items(this, intent) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                viewModel.cancel()
                finish()
            }
        })

        setContent {
            WeChatBridgeTheme {
                val state by viewModel.state.collectAsStateWithLifecycle()
                if (silent) {
                    SilentReceipt(state)
                } else state?.let {
                    ReceiptSheet(
                        state = it,
                        onDone = ::finish,
                        onDeliverToLastTarget = ::deliverToLastTarget,
                        onAddToCollection = viewModel::addToCollection,
                    )
                }
            }
        }
    }

    /** Bubble mode: progress only for a long copy, finish on save, a Toast on failure. */
    @Composable
    private fun SilentReceipt(state: ReceiptUiState?) {
        when (SilentReceive.step(state)) {
            SilentReceive.Step.WAIT -> {
                var showProgress by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(SilentReceive.PROGRESS_DELAY_MILLIS)
                    showProgress = true
                }
                if (showProgress && state != null) ReceiptSheet(state = state, onDone = {})
            }
            SilentReceive.Step.FINISH -> LaunchedEffect(Unit) { finish() }
            SilentReceive.Step.FAIL -> LaunchedEffect(Unit) {
                val failure = (state as ReceiptUiState.NotSaved).failure
                Toast.makeText(
                    applicationContext,
                    getString(R.string.bubble_receive_failed, failure.message(resources)),
                    Toast.LENGTH_LONG,
                ).show()
                finish()
            }
        }
    }

    /** Opens the delivery panel in the main task with the last target preselected, and gets out of the way. */
    private fun deliverToLastTarget() {
        val launch = viewModel.deliverLaunch() ?: return
        startActivity(launch.intent(this))
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, android.R.anim.fade_out)
    }
}

class ReceiveViewModel(
    private val importer: UriImporter,
    /** A plain save: the relay list picks the batch up. */
    private val onSaved: () -> Unit = {},
    /** 「分批收集」 entry: the store adopts the marked batch and returns 「第 N 批」 (`RelayStore.adoptCollected`). */
    private val adoptCollected: suspend (UUID) -> Int? = { null },
    /** Receipt 「加入收集」 (`RelayStore.collect`): continue or start the open collection, return 「第 N 批」. */
    private val addToCollection: suspend (UUID) -> Int? = { null },
    /** Preferences' last target, for 「投给上次目标」. */
    private val lastTarget: suspend () -> String? = { null },
    /** A batch joined the open collection: post or update 「收集中 · N 批」 (`CollectNotification.sync`). */
    private val onCollected: () -> Unit = {},
    /** A plain save with a last target: post 「已存入 · 投给 X」 (`QuickDeliverNotification.post`). */
    private val onQuickDeliver: suspend (ReceiptUiState.Saved) -> Unit = {},
) : ViewModel() {
    private val _state = MutableStateFlow<ReceiptUiState?>(null)
    val state: StateFlow<ReceiptUiState?> = _state.asStateFlow()

    private var job: Job? = null
    private var collecting = false

    /** Idempotent: a recreated Activity (rotation) finds the import already running or done. */
    fun start(collect: Boolean, items: () -> List<ShareItem>) {
        if (_state.value != null) return
        _state.value = ReceiptUiState.Importing(collect)
        val parsed = items()
        job = viewModelScope.launch {
            val outcome = importer.import(parsed, collect)
            var receipt = ReceiptUiState.from(outcome, collect)
            if (receipt is ReceiptUiState.Saved) {
                receipt = if (collect) {
                    // As on iOS, a collected batch gets no quick delivery: the next batch follows at once.
                    val number = runCatching { adoptCollected(receipt.batchId) }.getOrNull()
                    if (number != null) runCatching(onCollected)
                    receipt.copy(collectedBatchNumber = number)
                } else {
                    onSaved()
                    receipt.copy(lastTargetId = runCatching { lastTarget() }.getOrNull())
                }
            }
            _state.value = receipt
            if (receipt is ReceiptUiState.Saved && !collect && receipt.lastTargetId != null) {
                runCatching { onQuickDeliver(receipt) }
            }
        }
    }

    /** 「加入收集」: once; the receipt then shows 「已收第 N 批」. */
    fun addToCollection() {
        val saved = _state.value as? ReceiptUiState.Saved ?: return
        if (collecting || saved.collectedBatchNumber != null) return
        collecting = true
        viewModelScope.launch {
            val number = runCatching { addToCollection(saved.batchId) }.getOrNull()
            if (number != null) runCatching(onCollected)
            _state.update { current ->
                if (number != null && current is ReceiptUiState.Saved && current.batchId == saved.batchId) {
                    current.copy(collectedBatchNumber = number)
                } else {
                    current
                }
            }
            collecting = false
        }
    }

    /** What 「投给上次目标」 opens; null when there is no last target (the button is hidden then). */
    fun deliverLaunch(): DeliverLaunch? {
        val saved = _state.value as? ReceiptUiState.Saved ?: return null
        val target = saved.lastTargetId ?: return null
        return DeliverLaunch.of(saved.batchId, target)
    }

    /** Cancelling mid-copy discards staging inside [UriImporter]; after commit it changes nothing. */
    fun cancel() {
        job?.cancel()
    }
}

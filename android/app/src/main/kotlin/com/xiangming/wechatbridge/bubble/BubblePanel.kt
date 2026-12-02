package com.xiangming.wechatbridge.bubble

import android.content.ClipData
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.DragEvent
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.deliver.PromptClipboard
import com.xiangming.wechatbridge.deliver.ShareFileProvider
import com.xiangming.wechatbridge.fill.FillAccess
import com.xiangming.wechatbridge.ui.relay.RelayCardText
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import com.xiangming.wechatbridge.ui.theme.pressScale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.time.Instant
import java.time.ZoneId

/** What the panel's buttons do; the service carries them out and closes the panel. */
internal interface BubblePanelActions {
    fun openBatch(entry: RelayEntry)
    fun mergeAll(staged: List<RelayEntry>)
    fun openApp()
    fun hideBubble()
    fun dismiss()

    /** 「填入」: close the panel and put [text] into the input box of the app in front (never sends). */
    fun fill(text: String)
    fun openAccessibilitySettings()
    fun openAppDetails()
}

/** What the panel needs from the service for dragging text out. */
internal interface BubbleDragHost {
    /** [BubbleDragText.build] for [entries]; blocking, called on an IO dispatcher. */
    fun build(entries: List<RelayEntry>): DragText

    /** [PromptClipboard.copy]. */
    fun copy(text: String): PromptClipboard.Result

    /** The ball window lets drops through while a drag is out. */
    fun setBallDragging(dragging: Boolean)

    /** [BubbleMedia.scan] for [entry]; blocking, called on an IO dispatcher. */
    fun media(entry: RelayEntry): BatchMedia

    /** A fresh, empty directory under `cacheDir/deliveries/` for one drag's copies. */
    fun newMediaDirectory(): File

    /** Whether the fill accessibility service is on and connected. */
    fun fillState(): FillAccess.State
}

/** Long press and copy, from the panel's rows and the merge button to [BubblePanelWindow]. */
internal interface BubbleDragActions {
    fun drag(source: View, title: String, entries: List<RelayEntry>, style: DragShadowStyle)
    fun copy(entries: List<RelayEntry>)

    /** Up to [BubbleMedia.MAX_IMAGES] of the batch's images, as content URIs. */
    fun dragImages(source: View, entry: RelayEntry, style: DragShadowStyle)

    /** The batch's original chat ZIP, as one content URI. */
    fun dragArchive(source: View, entry: RelayEntry, style: DragShadowStyle)

    /** A tap on a capsule: say it takes a long press. */
    fun capsuleHint()

    /** 「填入」 / 「全部填入」: the same text as a drag, into the front app's input box. */
    fun fill(entries: List<RelayEntry>)

    /** Leaves the 「开启一键填入」 guide for the list again. */
    fun closeFillGuide()

    object None : BubbleDragActions {
        override fun fill(entries: List<RelayEntry>) = Unit
        override fun closeFillGuide() = Unit
        override fun drag(source: View, title: String, entries: List<RelayEntry>, style: DragShadowStyle) = Unit
        override fun copy(entries: List<RelayEntry>) = Unit
        override fun dragImages(source: View, entry: RelayEntry, style: DragShadowStyle) = Unit
        override fun dragArchive(source: View, entry: RelayEntry, style: DragShadowStyle) = Unit
        override fun capsuleHint() = Unit
    }
}

/**
 * Real cross-window frosted glass on Android 12+. Older releases keep the opaque
 * panel fill instead. Radius is converted from dp because WindowManager uses pixels.
 */
internal object BubbleWindowBlur {
    private const val RADIUS_DP = 28

    fun apply(params: WindowManager.LayoutParams, enabled: Boolean, density: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        params.flags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        }
        params.blurBehindRadius = if (enabled) (RADIUS_DP * density).toInt() else 0
    }
}

/**
 * The staged list, in a full-screen overlay window over whatever app is in
 * front: a scrim (tap to close) and a card beside the ball's edge. The window
 * takes focus so the back key closes it.
 */
internal class BubblePanelWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val owner: OverlayOwner,
    private val staged: StateFlow<List<RelayEntry>>,
    private val actions: BubblePanelActions,
    private val host: BubbleDragHost,
) : BubbleDragActions {
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Drag texts for this opening of the panel, by batch ids; built once each. */
    private val texts = HashMap<String, Deferred<DragText>>()

    /** Images and archive per batch, for this opening; the capsules show once known. */
    private val scans = HashMap<UUID, Deferred<BatchMedia>>()
    private val media = MutableStateFlow<Map<UUID, BatchMedia>>(emptyMap())

    /** Shown instead of the list after 「填入」 while the accessibility service is not ready. */
    private val fillGuide = MutableStateFlow<FillAccess.State?>(null)

    /** Drives smooth scale + fade collapse before removing the overlay window. */
    private val panelVisible = MutableStateFlow(true)
    private var dismissing = false

    @OptIn(ExperimentalCoroutinesApi::class)
    private val mediaDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var dragging = false

    /** Copies of the drag in progress; removed again when nothing took them. */
    private var dragDirectory: File? = null

    val isShown: Boolean get() = root != null

    private fun requestAnimatedDismiss() {
        if (dismissing || root == null) return
        dismissing = true
        panelVisible.value = false
        scope.launch {
            delay(COLLAPSE_ANIM_MILLIS)
            actions.dismiss()
        }
    }

    fun show(placement: BubblePlacement): Boolean {
        if (root != null) return true
        dismissing = false
        panelVisible.value = true
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "WeChatBridgeBubblePanel"
            BubbleWindowBlur.apply(this, enabled = true, density = context.resources.displayMetrics.density)
        }
        val layer = BackLayer(context) { requestAnimatedDismiss() }
        val animatedActions = object : BubblePanelActions by actions {
            override fun dismiss() = requestAnimatedDismiss()
        }
        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                WeChatBridgeTheme {
                    val list by staged.collectAsStateWithLifecycle()
                    val known by media.collectAsStateWithLifecycle()
                    val guide by fillGuide.collectAsStateWithLifecycle()
                    val visible by panelVisible.collectAsStateWithLifecycle()
                    BubblePanelContent(
                        staged = list,
                        placement = placement,
                        actions = animatedActions,
                        drag = this@BubblePanelWindow,
                        media = known,
                        fillGuide = guide,
                        visible = visible,
                    )
                }
            }
        }
        layer.addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        owner.attach(layer)
        return try {
            windowManager.addView(layer, params)
            root = layer
            this.params = params
            prefetch(staged.value)
            scope.launch { staged.collect { list -> list.take(BubbleStaging.PANEL_LIMIT).forEach(::scan) } }
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun remove() {
        val view = root ?: return
        root = null
        params = null
        if (dragging) {
            dragging = false
            host.setBallDragging(false)
            // A drop may still come: leave the copies to the deliveries clean-up.
            dragDirectory = null
        }
        discardDragDirectory()
        scope.cancel()
        runCatching { windowManager.removeViewImmediate(view) }
    }

    // region Drag out

    /** The first rows, one at a time in the background, so a long press usually finds its text ready. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun prefetch(entries: List<RelayEntry>) {
        val background = Dispatchers.IO.limitedParallelism(1)
        entries.take(PREFETCH_LIMIT).filterNot(BubbleDragText::isTextless).forEach { text(listOf(it), background) }
    }

    private fun text(entries: List<RelayEntry>, dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO): Deferred<DragText> {
        val key = entries.joinToString(",") { it.id.toString() }
        return texts.getOrPut(key) { scope.async(dispatcher) { host.build(entries) } }
    }

    override fun drag(source: View, title: String, entries: List<RelayEntry>, style: DragShadowStyle) {
        if (dragging || root == null) return
        if (BubbleDragText.allTextless(entries)) {
            toast(R.string.bubble_drag_no_text)
            return
        }
        scope.launch {
            when (val result = text(entries).await()) {
                is DragText.Ready -> begin(source, title, result.text, style)
                else -> toast(messageFor(result))
            }
        }
    }

    override fun copy(entries: List<RelayEntry>) {
        if (dragging || root == null) return
        if (BubbleDragText.allTextless(entries)) {
            toast(R.string.bubble_drag_no_text)
            return
        }
        scope.launch {
            when (val result = text(entries).await()) {
                is DragText.Ready -> when (val copied = host.copy(result.text)) {
                    is PromptClipboard.Result.Copied -> {
                        // Android 13+ confirms a copy itself; saying it twice is noise.
                        if (!copied.systemConfirms) toast(R.string.bubble_copy_done)
                        actions.dismiss()
                    }
                    else -> toast(R.string.bubble_copy_failed)
                }
                else -> toast(messageFor(result))
            }
        }
    }

    private fun begin(source: View, title: String, text: String, style: DragShadowStyle) {
        // Plain text only: a URI in the clip makes some input boxes refuse it or paste the URI.
        val clip = ClipData.newPlainText(CLIP_LABEL, text)
        start(source, clip, DragCardShadow(context, title, style), View.DRAG_FLAG_GLOBAL, R.string.bubble_drag_not_dropped)
    }

    private fun scan(entry: RelayEntry): Deferred<BatchMedia> = scans.getOrPut(entry.id) {
        scope.async(mediaDispatcher) { runCatching { host.media(entry) }.getOrDefault(BatchMedia.EMPTY) }.also { job ->
            scope.launch { val found = job.await(); media.update { it + (entry.id to found) } }
        }
    }

    override fun dragImages(source: View, entry: RelayEntry, style: DragShadowStyle) {
        if (dragging || root == null) return
        scope.launch {
            val selection = BubbleMedia.select(scan(entry).await().images)
            if (selection.files.isEmpty()) {
                toast(if (BubbleDragText.isTextless(entry)) R.string.bubble_drag_nothing else R.string.bubble_drag_no_images)
                return@launch
            }
            val title = context.resources.getQuantityString(R.plurals.bubble_media_images_shadow, selection.files.size, selection.files.size)
            val clip = stageClip(selection.files) ?: return@launch toast(R.string.bubble_drag_images_failed)
            if (selection.truncated) {
                Toast.makeText(context, context.getString(R.string.bubble_drag_images_limit, BubbleMedia.MAX_IMAGES), Toast.LENGTH_SHORT).show()
            }
            start(source, clip, DragCardShadow(context, title, style), URI_FLAGS, R.string.bubble_drag_images_not_dropped)
        }
    }

    override fun dragArchive(source: View, entry: RelayEntry, style: DragShadowStyle) {
        if (dragging || root == null) return
        scope.launch {
            val archive = scan(entry).await().archive ?: return@launch toast(R.string.bubble_drag_archive_failed)
            val clip = stageClip(listOf(archive)) ?: return@launch toast(R.string.bubble_drag_archive_failed)
            start(source, clip, DragCardShadow(context, archive.name, style), URI_FLAGS, R.string.bubble_drag_file_not_dropped)
        }
    }

    override fun capsuleHint() = toast(R.string.bubble_capsule_hint)

    override fun fill(entries: List<RelayEntry>) {
        if (dragging || root == null) return
        if (BubbleDragText.allTextless(entries)) {
            toast(R.string.bubble_drag_no_text)
            return
        }
        val state = host.fillState()
        if (state != FillAccess.State.READY) {
            fillGuide.value = state
            return
        }
        scope.launch {
            when (val result = text(entries).await()) {
                is DragText.Ready -> actions.fill(result.text)
                else -> toast(messageFor(result))
            }
        }
    }

    override fun closeFillGuide() {
        fillGuide.value = null
    }

    /** Copies into a fresh directory under deliveries/ (off the main thread), then one URI item each. */
    private suspend fun stageClip(files: List<DragFile>): ClipData? {
        discardDragDirectory()
        val staged = withContext(Dispatchers.IO) {
            var made: File? = null
            runCatching {
                val dir = host.newMediaDirectory().also { made = it }
                dir to BubbleMedia.stage(files, dir).map { ShareFileProvider.uriFor(context, it.file, it.name) to it.mimeType }
            }.onFailure { made?.deleteRecursively() }.getOrNull()
        } ?: return null
        if (root == null) {
            staged.first.deleteRecursively()
            return null
        }
        dragDirectory = staged.first
        return DragClip.build(CLIP_LABEL, staged.second)
    }

    private fun discardDragDirectory() {
        val dir = dragDirectory ?: return
        dragDirectory = null
        Thread { dir.deleteRecursively() }.start()
    }

    /**
     * Starts the drag and keeps the windows out of its way until it ends;
     * [notDropped] is the toast when nothing took it.
     */
    private fun start(source: View, clip: ClipData, shadow: View.DragShadowBuilder, flags: Int, @StringRes notDropped: Int) {
        if (dragging || root == null || !source.isAttachedToWindow) {
            discardDragDirectory()
            return
        }
        source.setOnDragListener { view, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENDED -> {
                    view.setOnDragListener(null)
                    val dropped = event.result
                    // After the system is done with the event; never remove the window mid-drag.
                    view.post { finish(dropped, notDropped) }
                    true
                }
                // Our window lets drops through; it is never the target.
                DragEvent.ACTION_DROP -> false
                else -> true
            }
        }
        val started = runCatching {
            source.startDragAndDrop(clip, shadow, null, flags)
        }.getOrDefault(false)
        if (!started) {
            source.setOnDragListener(null)
            discardDragDirectory()
            toast(R.string.bubble_drag_not_started)
            return
        }
        // Only after the drag holds the touch: changing flags first could cancel it.
        setDragging(true)
    }

    private fun finish(dropped: Boolean, @StringRes notDropped: Int) {
        if (!dragging) return
        setDragging(false)
        if (dropped) {
            // The target may still be reading: the copies stay until the deliveries clean-up.
            dragDirectory = null
            actions.dismiss()
            toast(R.string.bubble_drag_dropped)
        } else {
            discardDragDirectory()
            toast(notDropped)
        }
    }

    /** Out of the way while dragging: invisible, not touchable, not focused; but still added. */
    private fun setDragging(on: Boolean) {
        val view = root ?: return
        val p = params ?: return
        dragging = on
        p.flags = DragWindowFlags.flags(p.flags, dragging = on, focusableAtRest = false)
        view.alpha = if (on) 0f else 1f
        runCatching { windowManager.updateViewLayout(view, p) }
        host.setBallDragging(on)
    }

    private fun messageFor(result: DragText): Int = when (result) {
        DragText.TooLarge -> R.string.bubble_drag_too_large
        DragText.Failed -> R.string.bubble_drag_failed
        else -> R.string.bubble_drag_no_text
    }

    private fun toast(@StringRes id: Int) {
        Toast.makeText(context, id, Toast.LENGTH_SHORT).show()
    }

    // endregion

    /** Container for the panel overlay; stays non-focusable so underlying apps keep IME/input focus. */
    private class BackLayer(context: Context, private val onBack: () -> Unit) : FrameLayout(context) {
        init {
            isFocusable = false
            isFocusableInTouchMode = false
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onBack()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    private companion object {
        const val CLIP_LABEL = "WeChatBridge"
        const val PREFETCH_LIMIT = 5
        const val COLLAPSE_ANIM_MILLIS = 150L

        /** The drop target may read the content URIs (granted only on a drop). */
        const val URI_FLAGS = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
    }
}

@Composable
internal fun BubblePanelContent(
    staged: List<RelayEntry>,
    placement: BubblePlacement,
    actions: BubblePanelActions,
    drag: BubbleDragActions = BubbleDragActions.None,
    media: Map<UUID, BatchMedia> = emptyMap(),
    fillGuide: FillAccess.State? = null,
    now: Instant = Instant.now(),
    visible: Boolean = true,
) {
    val resources = LocalContext.current.resources
    val view = LocalView.current
    val colors = MaterialTheme.colorScheme
    val ext = LocalAppColors.current
    val shadow = DragShadowStyle(colors.primaryContainer.toArgb(), colors.onPrimaryContainer.toArgb())
    val text = remember(resources, now) { RelayCardText(resources, now, ZoneId.systemDefault()) }
    val horizontal = if (placement.edge == BubbleEdge.LEFT) -1f else 1f
    val vertical = (placement.yFraction.coerceIn(0f, 1f) * 2f - 1f)

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val active = entered && visible

    val scrimAlpha by animateFloatAsState(
        targetValue = if (active) 0.30f else 0f,
        animationSpec = tween(durationMillis = if (active) 180 else 140),
        label = "panelScrimAlpha",
    )
    val cardScale by animateFloatAsState(
        targetValue = if (active) 1f else 0.92f,
        animationSpec = if (active) AppMotion.snappySpring() else tween(durationMillis = 140),
        label = "panelCardScale",
    )
    val cardSlideFraction by animateFloatAsState(
        targetValue = if (active) 0f else 1f,
        animationSpec = if (active) AppMotion.snappySpring() else tween(durationMillis = 140),
        label = "panelCardSlide",
    )
    val cardAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = if (active) 160 else 130),
        label = "panelCardAlpha",
    )
    val origin = remember(placement) {
        TransformOrigin(
            pivotFractionX = if (placement.edge == BubbleEdge.LEFT) 0.04f else 0.96f,
            pivotFractionY = placement.yFraction.coerceIn(0.15f, 0.85f),
        )
    }
    val panelSurfaceColor = colors.surface.copy(alpha = if (ext.isDark) 0.97f else 0.98f)
    val panelBorderColor = if (ext.isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.72f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scrim.copy(alpha = scrimAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = stringResource(R.string.bubble_panel_close),
                role = Role.Button,
                onClick = actions::dismiss,
            )
            .safeDrawingPadding()
            .padding(14.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = panelSurfaceColor,
            border = BorderStroke(1.dp, panelBorderColor),
            shadowElevation = 16.dp,
            modifier = Modifier
                .align(BiasAlignment(horizontal, vertical))
                .widthIn(max = 356.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = cardScale
                    scaleY = cardScale
                    translationX = cardSlideFraction * (if (placement.edge == BubbleEdge.LEFT) -28f else 28f)
                    alpha = cardAlpha
                    transformOrigin = origin
                }
                // Taps on the card itself must not reach the scrim.
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.padding(top = 14.dp, bottom = 14.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp),
                ) {
                    if (staged.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(colors.primary),
                        )
                    }
                    Text(
                        text = if (staged.isEmpty()) {
                            stringResource(R.string.bubble_panel_title_empty)
                        } else {
                            pluralStringResource(R.plurals.bubble_panel_title, staged.size, staged.size)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = actions::dismiss,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.bubble_panel_close),
                            tint = ext.onSurfaceMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                if (fillGuide == null && staged.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.bubble_drag_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.onSurfaceMuted,
                        modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 6.dp),
                    )
                }
                if (fillGuide != null) {
                    // In place of the list until 「返回」.
                    FillGuide(fillGuide, actions, drag)
                } else if (staged.isEmpty()) {
                    Text(
                        text = stringResource(R.string.bubble_panel_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    )
                } else {
                    val shown = staged.take(BubbleStaging.PANEL_LIMIT)
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        itemsIndexed(shown, key = { _, it -> it.id }) { index, entry ->
                            val title = text.title(entry)
                            val found = media[entry.id] ?: BatchMedia.EMPTY
                            // Nothing readable: the row itself carries the images.
                            val imagesOnRow = BubbleDragText.isTextless(entry)
                            StagedRow(
                                title = title,
                                detail = listOfNotNull(entry.summary?.let(text::counts), text.time(entry))
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · "),
                                deliverLabel = stringResource(R.string.bubble_panel_open_batch, title),
                                onClick = { actions.openBatch(entry) },
                                longClickLabel = stringResource(
                                    if (imagesOnRow) R.string.bubble_drag_images_action else R.string.bubble_drag_action,
                                ),
                                onLongClick = {
                                    if (imagesOnRow) drag.dragImages(view, entry, shadow) else drag.drag(view, title, listOf(entry), shadow)
                                },
                                hasText = !imagesOnRow,
                                onDragText = { drag.drag(view, title, listOf(entry), shadow) },
                                onCopy = { drag.copy(listOf(entry)) },
                                // Only attachments: nothing to type into a box.
                                onFill = if (imagesOnRow) null else ({ drag.fill(listOf(entry)) }),
                                imageCount = found.images.size,
                                showPlainImageCapsule = imagesOnRow && found.images.isEmpty(),
                                hasArchive = found.archive != null,
                                onDragImages = { drag.dragImages(view, entry, shadow) },
                                onDragArchive = { drag.dragArchive(view, entry, shadow) },
                                onCapsuleTap = drag::capsuleHint,
                            )
                            if (index < shown.lastIndex) {
                                HorizontalDivider(
                                    color = ext.subtleDivider,
                                    modifier = Modifier.padding(horizontal = 18.dp),
                                )
                            }
                        }
                    }
                    if (staged.size > shown.size) {
                        Text(
                            text = pluralStringResource(R.plurals.bubble_panel_more, staged.size - shown.size, staged.size - shown.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.onSurfaceMuted,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                        )
                    }
                    if (staged.size > 1) {
                        val canFillAll = !BubbleDragText.allTextless(staged)
                        val primaryLabel = if (canFillAll) {
                            pluralStringResource(R.plurals.bubble_panel_merge_fill_all, staged.size, staged.size)
                        } else {
                            pluralStringResource(R.plurals.bubble_panel_merge_all, staged.size, staged.size)
                        }
                        MergePrimaryButton(
                            label = primaryLabel,
                            onClick = {
                                if (canFillAll) {
                                    drag.fill(BubbleDragText.mergeOrder(staged))
                                } else {
                                    actions.mergeAll(staged)
                                }
                            },
                            onLongClick = {
                                drag.drag(view, primaryLabel, BubbleDragText.mergeOrder(staged), shadow)
                            },
                        )
                    }
                }
                HorizontalDivider(
                    color = ext.subtleDivider,
                    modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    val openInteraction = remember { MutableInteractionSource() }
                    Button(
                        onClick = actions::openApp,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.surfaceSub,
                            contentColor = colors.onSurface,
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                        interactionSource = openInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .pressScale(openInteraction),
                    ) {
                        Text(
                            text = stringResource(R.string.bubble_panel_open_app),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    }
                    TextButton(
                        onClick = actions::hideBubble,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.bubble_panel_hide),
                            style = MaterialTheme.typography.labelMedium,
                            color = ext.onSurfaceMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** 底部主按钮：微信绿 12dp 圆角，纯文字「全部合并填入」，支持长按拖出合并全文。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MergePrimaryButton(label: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(12.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp)
            .pressScale(interaction)
            .clip(shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = stringResource(R.string.bubble_drag_action),
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StagedRow(
    title: String,
    detail: String,
    deliverLabel: String,
    longClickLabel: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    hasText: Boolean,
    onDragText: () -> Unit,
    onCopy: () -> Unit,
    onFill: (() -> Unit)? = null,
    imageCount: Int = 0,
    showPlainImageCapsule: Boolean = false,
    hasArchive: Boolean = false,
    onDragImages: () -> Unit = {},
    onDragArchive: () -> Unit = {},
    onCapsuleTap: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val ext = LocalAppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClickLabel = deliverLabel,
                role = Role.Button,
                onLongClickLabel = longClickLabel,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 11.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.onSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (onFill != null) {
                val fillInteraction = remember { MutableInteractionSource() }
                val fillShape = RoundedCornerShape(10.dp)
                Surface(
                    shape = fillShape,
                    color = ext.primarySoft,
                    contentColor = colors.primary,
                    modifier = Modifier
                        .pressScale(fillInteraction, targetScale = 0.95f)
                        .clip(fillShape)
                        .clickable(
                            interactionSource = fillInteraction,
                            indication = null,
                            role = Role.Button,
                            onClickLabel = stringResource(R.string.fill_action_batch, title),
                            onClick = onFill,
                        ),
                ) {
                    Text(
                        text = stringResource(R.string.bubble_action_fill),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                    )
                }
            }
        }
        val showImagesCapsule = imageCount > 0 || showPlainImageCapsule
        if (hasText || showImagesCapsule || hasArchive) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .horizontalScroll(rememberScrollState()),
            ) {
                if (hasText) {
                    DragCapsule(
                        label = stringResource(R.string.bubble_capsule_text),
                        longClickLabel = stringResource(R.string.bubble_drag_action),
                        onClick = onCapsuleTap,
                        onLongClick = onDragText,
                    )
                }
                if (showImagesCapsule) {
                    val shownCount = minOf(imageCount.coerceAtLeast(1), BubbleMedia.MAX_IMAGES)
                    DragCapsule(
                        label = if (imageCount > 0) {
                            stringResource(R.string.bubble_capsule_drag_images, imageCount)
                        } else {
                            stringResource(R.string.bubble_capsule_drag_images_plain)
                        },
                        longClickLabel = pluralStringResource(R.plurals.bubble_capsule_images_action, shownCount, shownCount),
                        onClick = onCapsuleTap,
                        onLongClick = onDragImages,
                    )
                }
                if (hasArchive) {
                    DragCapsule(
                        label = stringResource(R.string.bubble_capsule_archive),
                        longClickLabel = stringResource(R.string.bubble_capsule_archive_action),
                        onClick = onCapsuleTap,
                        onLongClick = onDragArchive,
                    )
                }
                if (hasText) {
                    TapCapsule(
                        label = stringResource(R.string.bubble_action_copy),
                        clickLabel = stringResource(R.string.bubble_copy_batch, title),
                        onClick = onCopy,
                    )
                }
            }
        }
    }
}

/** 「开启一键填入」, in place of the list: what the service does, and the system pages to turn it on. */
@Composable
private fun FillGuide(state: FillAccess.State, actions: BubblePanelActions, drag: BubbleDragActions) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text(stringResource(R.string.fill_guide_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(if (state == FillAccess.State.NOT_RUNNING) R.string.fill_guide_not_running else R.string.fill_guide_off),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (FillAccess.mayBeRestricted) {
            Text(
                stringResource(R.string.fill_guide_restricted),
                style = MaterialTheme.typography.bodySmall,
                color = LocalAppColors.current.onSurfaceMuted,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        ) {
            TextButton(onClick = drag::closeFillGuide) { Text(stringResource(R.string.fill_guide_back)) }
            Box(Modifier.weight(1f))
            if (FillAccess.mayBeRestricted) {
                OutlinedButton(
                    onClick = actions::openAppDetails,
                    shape = RoundedCornerShape(12.dp),
                ) { Text(stringResource(R.string.fill_guide_open_details)) }
            }
            Button(
                onClick = actions::openAccessibilitySettings,
                shape = RoundedCornerShape(12.dp),
            ) { Text(stringResource(R.string.fill_guide_open_settings)) }
        }
    }
}

/** 纯文字拖拽胶囊：长按拖出文字 / 图片 / 原包。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DragCapsule(
    label: String,
    longClickLabel: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        color = LocalAppColors.current.surfaceSub,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(0.75.dp, LocalAppColors.current.subtleDivider),
        modifier = Modifier
            .pressScale(interaction, targetScale = 0.96f)
            .clip(shape)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = longClickLabel,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.heightIn(min = 26.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** 轻量点按胶囊（例如单行「复制」）。 */
@Composable
private fun TapCapsule(
    label: String,
    clickLabel: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        color = LocalAppColors.current.surfaceSub,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(0.75.dp, LocalAppColors.current.subtleDivider),
        modifier = Modifier
            .pressScale(interaction, targetScale = 0.96f)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = clickLabel,
                onClick = onClick,
            ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.heightIn(min = 26.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

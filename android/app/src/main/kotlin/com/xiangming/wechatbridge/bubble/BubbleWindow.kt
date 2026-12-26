package com.xiangming.wechatbridge.bubble

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import com.xiangming.wechatbridge.ui.theme.WeChatGreen
import com.xiangming.wechatbridge.ui.theme.WeChatGreenDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Touch target width and window height for the slim edge handle (64dp << Android's 200dp exclusion limit). */
internal const val EDGE_TOUCH_WIDTH_DP = 26
internal const val EDGE_PILL_WINDOW_WIDTH_DP = 188
internal const val EDGE_WINDOW_HEIGHT_DP = 64

/**
 * Slim translucent edge handle tucked flush to the LEFT or RIGHT screen edge.
 *
 * - Idle auto-fade: fades to alpha 0.28f after 3000ms without touch or arrival; restores on touch/arrival.
 * - Incoming share micro-pill: expands inward for ~1800ms showing "+1 · 暂存 N 批" then springs back.
 * - Gestures: tap or inward swipe opens the staged panel; vertical drag repositions along the edge;
 *   horizontal drag past screen midline snaps to the opposite edge with a damped spring.
 * - Tightly sets `View.setSystemGestureExclusionRects` around the 64dp handle to avoid back-gesture conflicts.
 */
internal class BubbleWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val owner: OverlayOwner,
    private val settings: BubbleSettings,
    private val count: StateFlow<Int>,
    private val pulse: StateFlow<Int>,
    private val onTap: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val handleWindowWidth = (EDGE_TOUCH_WIDTH_DP * density).roundToInt()
    private val pillWindowWidth = (EDGE_PILL_WINDOW_WIDTH_DP * density).roundToInt()
    private val windowHeight = (EDGE_WINDOW_HEIGHT_DP * density).roundToInt()
    private val swipeOpenThreshold = SWIPE_OPEN_DP * density

    private val mainHandler = Handler(Looper.getMainLooper())
    private var snapAnimator: ValueAnimator? = null
    private var currentWindowWidth = handleWindowWidth
    private var pillExpandedWindow = false

    private val dockedEdge = MutableStateFlow(settings.placement.edge)
    private val touched = MutableStateFlow(false)
    private val interactionTick = MutableStateFlow(0)
    private val microPillVisible = MutableStateFlow(false)

    private val hidePillRunnable = Runnable {
        microPillVisible.value = false
        mainHandler.removeCallbacks(shrinkWindowRunnable)
        mainHandler.postDelayed(shrinkWindowRunnable, MICRO_PILL_EXIT_MILLIS)
    }

    private val shrinkWindowRunnable = Runnable {
        setPillWindowExpanded(false)
    }

    @SuppressLint("RtlHardcoded")
    private val params = WindowManager.LayoutParams(
        handleWindowWidth,
        windowHeight,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Absolute LEFT: x counts from the left edge whatever the layout direction.
        gravity = Gravity.TOP or Gravity.LEFT
        title = "WeChatBridgeEdgeHandle"
    }

    private val root: TouchLayer = TouchLayer(context).apply {
        contentDescription = describe(count.value)
        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                WeChatBridgeTheme {
                    val n by count.collectAsStateWithLifecycle()
                    val p by pulse.collectAsStateWithLifecycle()
                    val edge by dockedEdge.collectAsStateWithLifecycle()
                    val isTouched by touched.collectAsStateWithLifecycle()
                    val tick by interactionTick.collectAsStateWithLifecycle()
                    val pillShown by microPillVisible.collectAsStateWithLifecycle()
                    EdgeHandle(
                        count = n,
                        pulse = p,
                        edge = edge,
                        isTouched = isTouched,
                        interactionTick = tick,
                        microPillVisible = pillShown,
                    )
                }
            }
        }
        addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        owner.attach(this)
    }

    var isShown = false
        private set

    /** Adds the window; false when the system refuses (permission gone). */
    fun show(): Boolean {
        if (isShown) {
            root.visibility = View.VISIBLE
            wakeIdleTimer()
            root.updateExclusionRects()
            return true
        }
        val placement = settings.placement
        dockedEdge.value = placement.edge
        place(placement)
        return try {
            windowManager.addView(root, params)
            isShown = true
            wakeIdleTimer()
            root.updateExclusionRects()
            true
        } catch (_: RuntimeException) {
            // BadTokenException / SecurityException when the overlay permission was withdrawn.
            false
        }
    }

    fun setVisible(visible: Boolean) {
        if (!visible) {
            collapseMicroPillImmediately()
        }
        root.visibility = if (visible) View.VISIBLE else View.GONE
        if (visible) {
            wakeIdleTimer()
            root.updateExclusionRects()
        }
    }

    /** Triggers the ~1800ms frosted micro-pill expansion on new incoming WeChat share. */
    fun showArrivalMicroPill() {
        if (!isShown || root.visibility != View.VISIBLE) return
        if (count.value <= 0) return
        wakeIdleTimer()
        mainHandler.removeCallbacks(hidePillRunnable)
        mainHandler.removeCallbacks(shrinkWindowRunnable)
        setPillWindowExpanded(true)
        microPillVisible.value = true
        mainHandler.postDelayed(hidePillRunnable, MICRO_PILL_DISPLAY_MILLIS)
    }

    /** While text is dragged out of the panel: let drops through to the app below ([DragWindowFlags]). */
    fun setDragging(dragging: Boolean) {
        val next = DragWindowFlags.flags(params.flags, dragging, focusableAtRest = false)
        if (next == params.flags) return
        params.flags = next
        update()
    }

    fun remove() {
        snapAnimator?.cancel()
        mainHandler.removeCallbacks(hidePillRunnable)
        mainHandler.removeCallbacks(shrinkWindowRunnable)
        microPillVisible.value = false
        pillExpandedWindow = false
        currentWindowWidth = handleWindowWidth
        params.width = handleWindowWidth
        if (!isShown) return
        isShown = false
        runCatching { windowManager.removeViewImmediate(root) }
    }

    fun updateDescription(n: Int) {
        root.contentDescription = describe(n)
    }

    /** Rotation or a new display size: the same edge and height share. */
    fun reposition() {
        if (!isShown) return
        snapAnimator?.cancel()
        collapseMicroPillImmediately()
        val placement = settings.placement
        dockedEdge.value = placement.edge
        place(placement)
        update()
        root.updateExclusionRects()
    }

    private fun wakeIdleTimer() {
        interactionTick.update { it + 1 }
    }

    private fun collapseMicroPillImmediately() {
        mainHandler.removeCallbacks(hidePillRunnable)
        mainHandler.removeCallbacks(shrinkWindowRunnable)
        microPillVisible.value = false
        setPillWindowExpanded(false)
    }

    private fun setPillWindowExpanded(expanded: Boolean) {
        if (pillExpandedWindow == expanded) return
        pillExpandedWindow = expanded
        val screen = screen()
        val targetWidth = if (expanded) pillWindowWidth.coerceAtMost(screen.width) else handleWindowWidth
        currentWindowWidth = targetWidth
        params.width = targetWidth
        params.x = BubbleGeometry.xFor(dockedEdge.value, screen.width, targetWidth)
        BubbleWindowBlur.apply(params, enabled = expanded, density = density)
        update()
        root.updateExclusionRects()
    }

    private fun describe(n: Int): String =
        context.resources.getQuantityString(R.plurals.bubble_ball_description, n, n)

    private fun place(placement: BubblePlacement) {
        val screen = screen()
        params.width = currentWindowWidth
        params.height = windowHeight
        params.x = BubbleGeometry.xFor(placement.edge, screen.width, currentWindowWidth)
        params.y = BubbleGeometry.yFor(placement.yFraction, screen.yRange)
    }

    private fun update() {
        if (!isShown) return
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun moveTo(x: Int, y: Int) {
        val screen = screen()
        params.x = BubbleGeometry.clampX(x, screen.width, currentWindowWidth)
        params.y = y.coerceIn(0, (screen.height - windowHeight).coerceAtLeast(0))
        update()
    }

    private fun settle(persistPlacement: Boolean = true) {
        val screen = screen()
        val placement = if (persistPlacement) {
            BubbleGeometry.snap(params.x, params.y, screen.width, currentWindowWidth, screen.yRange).also {
                settings.placement = it
                dockedEdge.value = it.edge
            }
        } else {
            settings.placement
        }
        val fromX = params.x
        val fromY = params.y
        val toX = BubbleGeometry.xFor(placement.edge, screen.width, currentWindowWidth)
        val toY = BubbleGeometry.yFor(placement.yFraction, screen.yRange)
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SNAP_MILLIS
            interpolator = DampedSpringInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                params.x = BubbleGeometry.clampX(
                    (fromX + (toX - fromX) * t).roundToInt(),
                    screen.width,
                    currentWindowWidth,
                )
                params.y = (fromY + (toY - fromY) * t).roundToInt()
                    .coerceIn(0, (screen.height - windowHeight).coerceAtLeast(0))
                update()
            }
            start()
        }
        root.updateExclusionRects()
    }

    /** Screen size and the band the handle may rest in (clear of the status and navigation bars). */
    private class Screen(val width: Int, val height: Int, val yRange: IntRange)

    private fun screen(): Screen {
        val width: Int
        val height: Int
        val top: Int
        val bottom: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            width = metrics.bounds.width()
            height = metrics.bounds.height()
            top = insets.top
            bottom = insets.bottom
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            width = metrics.widthPixels
            height = metrics.heightPixels
            top = (LEGACY_TOP_DP * density).roundToInt()
            bottom = (LEGACY_BOTTOM_DP * density).roundToInt()
        }
        return Screen(width, height, BubbleGeometry.yRange(height, windowHeight, top, bottom))
    }

    /**
     * Takes every touch from the ComposeView:
     * - Tap or inward swipe opens the staged panel.
     * - Vertical drag repositions along the edge.
     * - Horizontal drag past screen midline snaps to the opposite edge.
     * Also maintains tight [View.setSystemGestureExclusionRects] around the 64dp edge handle.
     */
    private inner class TouchLayer(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false
        private var downEdge = BubbleEdge.RIGHT

        init {
            isClickable = true
            isFocusable = false
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            updateExclusionRects()
        }

        fun updateExclusionRects() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
            val w = width.takeIf { it > 0 } ?: currentWindowWidth
            val h = height.takeIf { it > 0 } ?: windowHeight
            if (w <= 0 || h <= 0) return
            val edgeRect = if (dockedEdge.value == BubbleEdge.LEFT) {
                Rect(0, 0, handleWindowWidth.coerceAtMost(w), h)
            } else {
                Rect((w - handleWindowWidth).coerceAtLeast(0), 0, w, h)
            }
            systemGestureExclusionRects = listOf(edgeRect)
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    touched.value = true
                    wakeIdleTimer()
                    downX = event.rawX
                    downY = event.rawY
                    downEdge = dockedEdge.value
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && BubbleGeometry.isDrag(dx, dy, slop)) {
                        dragging = true
                        if (pillExpandedWindow) {
                            collapseMicroPillImmediately()
                            startX = params.x
                        }
                    }
                    if (dragging) moveTo(startX + dx.roundToInt(), startY + dy.roundToInt())
                }
                MotionEvent.ACTION_UP -> {
                    touched.value = false
                    wakeIdleTimer()
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    val crossThreshold = screen().width * CROSS_MIDLINE_FRACTION
                    when (
                        BubbleGeometry.classifyRelease(
                            edge = downEdge,
                            dx = dx,
                            dy = dy,
                            slop = slop,
                            swipeThreshold = swipeOpenThreshold,
                            crossThreshold = crossThreshold,
                        )
                    ) {
                        BubbleGeometry.EdgeGesture.TAP -> {
                            collapseMicroPillImmediately()
                            performClick()
                        }
                        BubbleGeometry.EdgeGesture.OPEN_PANEL -> {
                            collapseMicroPillImmediately()
                            settle(persistPlacement = false)
                            performClick()
                        }
                        BubbleGeometry.EdgeGesture.REPOSITION -> settle(persistPlacement = true)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    touched.value = false
                    wakeIdleTimer()
                    if (dragging) settle(persistPlacement = true)
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            onTap()
            return true
        }
    }

    /** Critically-to-lightly damped spring curve for tactile edge snapping without harsh bounce. */
    private class DampedSpringInterpolator(
        private val zeta: Double = 0.86,
        private val omega: Double = 11.0,
    ) : TimeInterpolator {
        private val omegaD = omega * sqrt(1.0 - zeta * zeta)
        private val endValue = raw(1.0)

        private fun raw(t: Double): Double {
            val decay = exp(-zeta * omega * t)
            return 1.0 - decay * (cos(omegaD * t) + (zeta * omega / omegaD) * sin(omegaD * t))
        }

        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            return (raw(input.toDouble()) / endValue).toFloat()
        }
    }

    companion object {
        private const val SNAP_MILLIS = 340L
        private const val LEGACY_TOP_DP = 32
        private const val LEGACY_BOTTOM_DP = 56
        private const val SWIPE_OPEN_DP = 28f
        private const val CROSS_MIDLINE_FRACTION = 0.32f
        private const val MICRO_PILL_DISPLAY_MILLIS = 1_800L
        private const val MICRO_PILL_EXIT_MILLIS = 260L
    }
}

private const val IDLE_DIM_DELAY_MILLIS = 3_000L
private const val IDLE_DIM_ALPHA = 0.28f

/**
 * 2026 极细半透明边缘把手 + 新分享入站微胶囊：
 * - 平时紧贴左/右屏边缘，仅宽 5dp × 高 52dp 的微信绿微渐变胶囊条（外包 26dp 隐形舒适触控区）；
 * - 静止 3 秒后平滑半隐至 alpha = 0.28f，触碰或新分享到达时立刻恢复 1.0f；
 * - 新分享入站时，从贴边一侧弹簧展开磨砂微胶囊（绿点 + `+1 · 暂存 N 批`），停留约 1.8 秒后回弹收起。
 */
@Composable
internal fun EdgeHandle(
    count: Int,
    pulse: Int,
    edge: BubbleEdge,
    isTouched: Boolean = false,
    interactionTick: Int = 0,
    microPillVisible: Boolean = false,
) {
    var prevCount by remember { mutableIntStateOf(count) }
    var prevPulse by remember { mutableIntStateOf(0) }
    var arrivalEvent by remember { mutableIntStateOf(0) }

    LaunchedEffect(count, pulse) {
        val countIncreased = count > prevCount
        val pulsed = pulse > prevPulse
        prevCount = count
        prevPulse = pulse
        if ((countIncreased || pulsed) && count > 0) {
            arrivalEvent++
        }
    }

    // 入站轻盈呼吸脉动
    val breatheScale = remember { Animatable(1f) }
    LaunchedEffect(arrivalEvent) {
        if (arrivalEvent > 0) {
            breatheScale.animateTo(1.12f, tween(durationMillis = 120))
            breatheScale.animateTo(1f, AppMotion.playfulSpring())
        }
    }

    // 静止 3 秒后自动半隐至 0.28f，触碰、交互、微胶囊展开或新分享到达时立刻恢复 1.0f
    var isIdle by remember { mutableStateOf(false) }
    LaunchedEffect(isTouched, interactionTick, arrivalEvent, microPillVisible) {
        isIdle = false
        if (!isTouched && !microPillVisible) {
            delay(IDLE_DIM_DELAY_MILLIS)
            isIdle = true
        }
    }

    val handleAlpha by animateFloatAsState(
        targetValue = if (isIdle) IDLE_DIM_ALPHA else 1f,
        animationSpec = tween(durationMillis = if (isIdle) 320 else 120),
        label = "edgeHandleIdleAlpha",
    )

    val barWidth by animateDpAsState(
        targetValue = if (isTouched || microPillVisible) 6.dp else 4.8.dp,
        animationSpec = AppMotion.snappySpring(),
        label = "edgeBarWidth",
    )
    val barHeight by animateDpAsState(
        targetValue = if (isTouched || microPillVisible) 56.dp else 52.dp,
        animationSpec = AppMotion.snappySpring(),
        label = "edgeBarHeight",
    )

    val pillProgress by animateFloatAsState(
        targetValue = if (microPillVisible && count > 0) 1f else 0f,
        animationSpec = if (microPillVisible) AppMotion.playfulSpring() else tween(durationMillis = 200),
        label = "edgeMicroPillProgress",
    )

    val isRight = edge == BubbleEdge.RIGHT
    val handleShape = if (isRight) {
        RoundedCornerShape(topStart = 999.dp, bottomStart = 999.dp, topEnd = 3.dp, bottomEnd = 3.dp)
    } else {
        RoundedCornerShape(topStart = 3.dp, bottomStart = 3.dp, topEnd = 999.dp, bottomEnd = 999.dp)
    }

    val barBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF0AD66C), WeChatGreen),
    )

    val handleBar: @Composable () -> Unit = {
        Box(
            contentAlignment = if (isRight) Alignment.CenterEnd else Alignment.CenterStart,
            modifier = Modifier
                .width(EDGE_TOUCH_WIDTH_DP.dp)
                .fillMaxHeight()
                .padding(
                    end = if (isRight) 2.dp else 0.dp,
                    start = if (isRight) 0.dp else 2.dp,
                ),
        ) {
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(barHeight)
                    .graphicsLayer {
                        val s = breatheScale.value
                        scaleX = s
                        scaleY = s
                        alpha = handleAlpha
                    }
                    .shadow(
                        elevation = if (isIdle) 0.dp else 5.dp,
                        shape = handleShape,
                        ambientColor = WeChatGreenDark.copy(alpha = 0.35f),
                        spotColor = WeChatGreen.copy(alpha = 0.45f),
                    )
                    .clip(handleShape)
                    .background(barBrush)
                    .border(
                        width = 0.75.dp,
                        color = Color.White.copy(alpha = if (isIdle) 0.22f else 0.42f),
                        shape = handleShape,
                    ),
            ) {
                if (count > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 5.dp)
                            .size(3.5.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.92f)),
                    )
                }
            }
        }
    }

    val microPill: @Composable () -> Unit = {
        if (pillProgress > 0.01f && count > 0) {
            val pillText = pluralStringResource(R.plurals.bubble_micro_pill, count, count)
            val slideOffsetPx = (1f - pillProgress) * (if (isRight) 26f else -26f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .graphicsLayer {
                        alpha = pillProgress.coerceIn(0f, 1f)
                        val s = 0.86f + 0.14f * pillProgress
                        scaleX = s
                        scaleY = s
                        translationX = slideOffsetPx
                        transformOrigin = TransformOrigin(if (isRight) 1f else 0f, 0.5f)
                    }
                    .shadow(
                        elevation = 8.dp,
                        shape = CircleShape,
                        ambientColor = Color.Black.copy(alpha = 0.28f),
                        spotColor = Color.Black.copy(alpha = 0.34f),
                    )
                    .clip(CircleShape)
                    .background(Color(0xDE141A24))
                    .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    .padding(horizontal = 11.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(WeChatGreen),
                )
                Text(
                    text = pillText,
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (isRight) Arrangement.End else Arrangement.Start,
        modifier = Modifier.fillMaxSize(),
    ) {
        if (isRight) {
            microPill()
            handleBar()
        } else {
            handleBar()
            microPill()
        }
    }
}

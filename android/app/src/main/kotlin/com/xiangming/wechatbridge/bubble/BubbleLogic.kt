package com.xiangming.wechatbridge.bubble

import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.receive.ReceiptUiState
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which screen edge the handle rests on. */
enum class BubbleEdge { LEFT, RIGHT }

/** Where the handle rests: an edge and how far down the usable height (0 = top, 1 = bottom). */
data class BubblePlacement(val edge: BubbleEdge, val yFraction: Float) {
    companion object {
        val DEFAULT = BubblePlacement(BubbleEdge.RIGHT, 0.6f)
    }
}

/**
 * Pure geometry for dragging, inward swipe, and snapping, in window pixels. Kept apart from
 * WindowManager so it can be unit tested; [BubbleWindow] feeds it the screen.
 */
object BubbleGeometry {
    /** Outcome of a touch sequence on the docked edge handle. */
    enum class EdgeGesture {
        /** Short press without moving past touch slop: open the staged panel. */
        TAP,

        /** Deliberate inward horizontal swipe from the docked edge: open the staged panel. */
        OPEN_PANEL,

        /** Vertical move or cross-screen horizontal drag: snap to edge & remember position. */
        REPOSITION,
    }

    /** Released left of the middle goes left; the middle itself goes right. */
    fun edgeFor(centerX: Int, screenWidth: Int): BubbleEdge =
        if (centerX * 2 < screenWidth) BubbleEdge.LEFT else BubbleEdge.RIGHT

    fun xFor(edge: BubbleEdge, screenWidth: Int, windowSize: Int): Int = when (edge) {
        BubbleEdge.LEFT -> 0
        BubbleEdge.RIGHT -> (screenWidth - windowSize).coerceAtLeast(0)
    }

    /** Valid window tops: below [topInset], with the window above [bottomInset]. */
    fun yRange(screenHeight: Int, windowSize: Int, topInset: Int, bottomInset: Int): IntRange {
        val top = topInset.coerceAtLeast(0)
        val bottom = (screenHeight - bottomInset - windowSize).coerceAtLeast(top)
        return top..bottom
    }

    fun clampX(x: Int, screenWidth: Int, windowSize: Int): Int =
        x.coerceIn(0, (screenWidth - windowSize).coerceAtLeast(0))

    fun yFor(fraction: Float, range: IntRange): Int {
        val f = if (fraction.isNaN()) BubblePlacement.DEFAULT.yFraction else fraction.coerceIn(0f, 1f)
        return range.first + ((range.last - range.first) * f).roundToInt()
    }

    fun fractionFor(y: Int, range: IntRange): Float {
        val span = range.last - range.first
        if (span <= 0) return 0.5f
        return (y.coerceIn(range) - range.first).toFloat() / span
    }

    /** Where a release at window position ([x], [y]) settles. */
    fun snap(x: Int, y: Int, screenWidth: Int, windowSize: Int, range: IntRange): BubblePlacement =
        BubblePlacement(edgeFor(x + windowSize / 2, screenWidth), fractionFor(y, range))

    /** Moved further than the touch slop: a drag, not a tap. */
    fun isDrag(dx: Float, dy: Float, slop: Int): Boolean = dx * dx + dy * dy > slop.toFloat() * slop

    /**
     * Classifies a touch release on the edge handle:
     * - within [slop] -> [EdgeGesture.TAP]
     * - mostly-horizontal inward pull between [swipeThreshold] and [crossThreshold] -> [EdgeGesture.OPEN_PANEL]
     * - otherwise -> [EdgeGesture.REPOSITION] (vertical slide or cross-screen edge switch)
     */
    fun classifyRelease(
        edge: BubbleEdge,
        dx: Float,
        dy: Float,
        slop: Int,
        swipeThreshold: Float,
        crossThreshold: Float,
    ): EdgeGesture {
        if (!isDrag(dx, dy, slop)) return EdgeGesture.TAP
        val inwardDx = if (edge == BubbleEdge.RIGHT) -dx else dx
        val mostlyHorizontal = abs(dx) > abs(dy) * 1.3f
        return if (inwardDx >= swipeThreshold && inwardDx < crossThreshold && mostlyHorizontal) {
            EdgeGesture.OPEN_PANEL
        } else {
            EdgeGesture.REPOSITION
        }
    }
}

/**
 * What the bubble counts: batches the relay would list under 「未投递」
 * (`RelayFilter.UNDELIVERED`, i.e. no `delivered` outcome yet), newest first.
 */
object BubbleStaging {
    /** The panel lists at most this many; 「全部合并投递」 still takes them all. */
    const val PANEL_LIMIT = 30

    fun staged(entries: List<RelayEntry>): List<RelayEntry> =
        entries.filter { !it.isDelivered }.sortedByDescending { it.batch.createdAt }

    /** Ids for 「全部合并投递」: oldest first, the order a merge reads in (as the relay's own selection). */
    fun mergeIds(staged: List<RelayEntry>): List<String> =
        staged.sortedBy { it.batch.createdAt }.map { it.id.toString().uppercase() }

    /** The badge: nothing for 0, the number up to 99, then 「99+」. */
    fun badge(count: Int): String? = when {
        count <= 0 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }

    /**
     * Bounce when a batch appears that was not there before and arrived after
     * [since] (the service start), so loading the existing list does not bounce.
     */
    fun shouldPulse(previous: Set<UUID>, current: List<RelayEntry>, since: Instant): Boolean =
        current.any { it.id !in previous && !it.batch.createdAt.isBefore(since) }
}

/** Should the service run (and silent receive stay active)? */
object BubbleGate {
    fun shouldRun(enabled: Boolean, canDrawOverlays: Boolean): Boolean = enabled && canDrawOverlays
}

/**
 * Whether the slim edge handle itself should be visible on screen.
 * The foreground service and [SilentReceive] stay active even when the handle
 * is hidden due to [autoHideWhenEmpty] or [zeroOverlayMode].
 */
object BubbleVisibility {
    fun shouldShowHandle(
        enabled: Boolean,
        canDrawOverlays: Boolean,
        stagedCount: Int,
        autoHideWhenEmpty: Boolean,
        zeroOverlayMode: Boolean,
        panelOpen: Boolean = false,
    ): Boolean {
        if (!BubbleGate.shouldRun(enabled, canDrawOverlays)) return false
        if (zeroOverlayMode) return false
        if (panelOpen) return false
        if (autoHideWhenEmpty && stagedCount <= 0) return false
        return true
    }

    /**
     * Whether an on-demand service instance (launched via QS Tile while the main switch is off)
     * is safe to stop. Must stay alive while the panel is open or an async fill is in progress.
     */
    fun shouldStopOnDemand(
        onDemandOnly: Boolean,
        enabled: Boolean,
        panelOpen: Boolean,
        fillInProgress: Boolean = false,
    ): Boolean = onDemandOnly && !enabled && !panelOpen && !fillInProgress
}

/**
 * The share receiver with the bubble on: no receipt card, back to the sender
 * as soon as the batch is in; only a failure says anything. Otherwise the
 * receipt card behaves as before.
 */
object SilentReceive {
    enum class Mode { RECEIPT, SILENT }

    enum class Step {
        /** Still copying: keep the Activity (the URI grant ends with it). */
        WAIT,

        /** Saved: finish at once; the bubble's count picks it up. */
        FINISH,

        /** Not saved: say why (Toast), then finish. */
        FAIL,
    }

    /** The bubble must actually be able to show, or the user would get no sign at all. */
    fun mode(bubbleEnabled: Boolean, canDrawOverlays: Boolean): Mode =
        if (BubbleGate.shouldRun(bubbleEnabled, canDrawOverlays)) Mode.SILENT else Mode.RECEIPT

    fun step(state: ReceiptUiState?): Step = when (state) {
        null, is ReceiptUiState.Importing -> Step.WAIT
        is ReceiptUiState.Saved -> Step.FINISH
        is ReceiptUiState.NotSaved -> Step.FAIL
    }

    /** A long copy shows the progress card after this, so a quick one never flashes it. */
    const val PROGRESS_DELAY_MILLIS = 400L
}

/** The settings switch. */
object BubbleToggle {
    enum class Action {
        /** Save on and start the service. */
        ENABLE,

        /** Open the system overlay page; decide again on return. */
        REQUEST_PERMISSION,

        /** Save off and stop the service. */
        DISABLE,
    }

    fun onSwitch(turnOn: Boolean, canDrawOverlays: Boolean): Action = when {
        !turnOn -> Action.DISABLE
        canDrawOverlays -> Action.ENABLE
        else -> Action.REQUEST_PERMISSION
    }

    /** Back from the system page (or resumed) while waiting for the permission: enable if it was granted. */
    fun onReturn(awaitingPermission: Boolean, canDrawOverlays: Boolean): Action? = when {
        !awaitingPermission -> null
        canDrawOverlays -> Action.ENABLE
        else -> null
    }

    /** HyperOS / MIUI also gate overlays behind their own 「后台弹出界面」 and 「显示悬浮窗」. */
    fun isXiaomi(manufacturer: String?, brand: String? = null): Boolean =
        listOf(manufacturer, brand).any { value ->
            val v = value?.lowercase().orEmpty()
            v.contains("xiaomi") || v.contains("redmi") || v.contains("poco")
        }
}

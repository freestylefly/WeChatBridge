package com.xiangming.wechatbridge.bubble

import com.xiangming.wechatbridge.core.inbox.BatchOutcome
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.receive.ReceiptUiState
import com.xiangming.wechatbridge.receive.ReceiveFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.UUID

class BubbleLogicTest {
    private val base = Instant.parse("2026-11-25T08:00:00Z")

    private fun entry(minutes: Long, outcome: BatchOutcome.Kind? = null, collecting: Boolean = false): RelayEntry {
        val created = base.plusSeconds(minutes * 60)
        val batch = ReadyBatch(
            id = UUID.randomUUID(),
            directory = File("."),
            createdAt = created,
            action = ShareAction.CLAUDE,
            items = emptyList(),
            outcome = outcome?.let { BatchOutcome(it, at = created) },
            isFirstSeen = false,
        )
        return RelayEntry(batch, null, collecting)
    }

    // region Geometry

    @Test
    fun releaseSnapsToTheNearerEdge() {
        assertEquals(BubbleEdge.LEFT, BubbleGeometry.edgeFor(centerX = 100, screenWidth = 1080))
        assertEquals(BubbleEdge.LEFT, BubbleGeometry.edgeFor(centerX = 539, screenWidth = 1080))
        assertEquals(BubbleEdge.RIGHT, BubbleGeometry.edgeFor(centerX = 540, screenWidth = 1080))
        assertEquals(BubbleEdge.RIGHT, BubbleGeometry.edgeFor(centerX = 1000, screenWidth = 1080))
    }

    @Test
    fun edgeXKeepsTheWindowOnScreen() {
        assertEquals(0, BubbleGeometry.xFor(BubbleEdge.LEFT, 1080, 150))
        assertEquals(930, BubbleGeometry.xFor(BubbleEdge.RIGHT, 1080, 150))
        assertEquals(0, BubbleGeometry.xFor(BubbleEdge.RIGHT, 100, 150))
        assertEquals(0, BubbleGeometry.clampX(-40, 1080, 150))
        assertEquals(930, BubbleGeometry.clampX(2000, 1080, 150))
        assertEquals(300, BubbleGeometry.clampX(300, 1080, 150))
    }

    @Test
    fun yRangeStaysClearOfTheBars() {
        assertEquals(80..1950, BubbleGeometry.yRange(screenHeight = 2400, windowSize = 150, topInset = 80, bottomInset = 300))
        // A screen too short collapses to the top, never inverts.
        assertEquals(80..80, BubbleGeometry.yRange(screenHeight = 200, windowSize = 150, topInset = 80, bottomInset = 300))
    }

    @Test
    fun fractionRoundTripsAndClamps() {
        val range = 100..1100
        assertEquals(100, BubbleGeometry.yFor(0f, range))
        assertEquals(600, BubbleGeometry.yFor(0.5f, range))
        assertEquals(1100, BubbleGeometry.yFor(1f, range))
        assertEquals(1100, BubbleGeometry.yFor(3f, range))
        assertEquals(100, BubbleGeometry.yFor(-1f, range))
        assertEquals(BubbleGeometry.yFor(BubblePlacement.DEFAULT.yFraction, range), BubbleGeometry.yFor(Float.NaN, range))
        assertEquals(0.25f, BubbleGeometry.fractionFor(350, range), 0.0001f)
        assertEquals(0f, BubbleGeometry.fractionFor(0, range), 0.0001f)
        assertEquals(1f, BubbleGeometry.fractionFor(5000, range), 0.0001f)
        assertEquals(0.5f, BubbleGeometry.fractionFor(80, 80..80), 0.0001f)
    }

    @Test
    fun snapRemembersEdgeAndHeightShare() {
        val placement = BubbleGeometry.snap(x = 20, y = 600, screenWidth = 1080, windowSize = 150, range = 100..1100)
        assertEquals(BubbleEdge.LEFT, placement.edge)
        assertEquals(0.5f, placement.yFraction, 0.0001f)
        val right = BubbleGeometry.snap(x = 600, y = 100, screenWidth = 1080, windowSize = 150, range = 100..1100)
        assertEquals(BubblePlacement(BubbleEdge.RIGHT, 0f), right)
    }

    @Test
    fun aMoveWithinTheSlopIsATap() {
        assertFalse(BubbleGeometry.isDrag(3f, 4f, slop = 5))
        assertTrue(BubbleGeometry.isDrag(3f, 4.1f, slop = 5))
        assertTrue(BubbleGeometry.isDrag(-30f, 0f, slop = 5))
    }

    @Test
    fun edgeGestureClassifiesTapInwardSwipeAndReposition() {
        val slop = 10
        val swipe = 70f
        val cross = 340f
        // Within slop -> TAP
        assertEquals(
            BubbleGeometry.EdgeGesture.TAP,
            BubbleGeometry.classifyRelease(BubbleEdge.RIGHT, dx = -4f, dy = 3f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
        // Right edge inward pull (leftward) -> OPEN_PANEL
        assertEquals(
            BubbleGeometry.EdgeGesture.OPEN_PANEL,
            BubbleGeometry.classifyRelease(BubbleEdge.RIGHT, dx = -120f, dy = 12f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
        // Left edge inward pull (rightward) -> OPEN_PANEL
        assertEquals(
            BubbleGeometry.EdgeGesture.OPEN_PANEL,
            BubbleGeometry.classifyRelease(BubbleEdge.LEFT, dx = 110f, dy = -10f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
        // Vertical drag along edge -> REPOSITION
        assertEquals(
            BubbleGeometry.EdgeGesture.REPOSITION,
            BubbleGeometry.classifyRelease(BubbleEdge.RIGHT, dx = -20f, dy = 180f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
        // Cross-midline drag to opposite edge -> REPOSITION
        assertEquals(
            BubbleGeometry.EdgeGesture.REPOSITION,
            BubbleGeometry.classifyRelease(BubbleEdge.RIGHT, dx = -420f, dy = 10f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
        // Outward pull -> REPOSITION (never opens panel)
        assertEquals(
            BubbleGeometry.EdgeGesture.REPOSITION,
            BubbleGeometry.classifyRelease(BubbleEdge.RIGHT, dx = 90f, dy = 0f, slop = slop, swipeThreshold = swipe, crossThreshold = cross),
        )
    }

    // endregion

    // region Staging

    @Test
    fun stagedIsUndeliveredNewestFirst() {
        val old = entry(1)
        val delivered = entry(2, BatchOutcome.Kind.DELIVERED)
        val failed = entry(3, BatchOutcome.Kind.FAILED)
        val newest = entry(4, collecting = true)
        val copied = entry(0, BatchOutcome.Kind.COPIED)
        val staged = BubbleStaging.staged(listOf(old, delivered, failed, newest, copied))
        // Same rule as the relay's 「未投递」 filter: everything but delivered.
        assertEquals(listOf(newest.id, failed.id, old.id, copied.id), staged.map { it.id })
    }

    @Test
    fun mergeAllIsOldestFirstInUppercase() {
        val a = entry(5)
        val b = entry(1)
        val c = entry(3)
        val ids = BubbleStaging.mergeIds(BubbleStaging.staged(listOf(a, b, c)))
        assertEquals(listOf(b, c, a).map { it.id.toString().uppercase() }, ids)
        assertEquals(emptyList<String>(), BubbleStaging.mergeIds(emptyList()))
    }

    @Test
    fun badgeHidesZeroAndCapsAt99() {
        assertNull(BubbleStaging.badge(0))
        assertNull(BubbleStaging.badge(-1))
        assertEquals("1", BubbleStaging.badge(1))
        assertEquals("99", BubbleStaging.badge(99))
        assertEquals("99+", BubbleStaging.badge(100))
    }

    @Test
    fun pulseOnlyForBatchesThatArriveAfterStart() {
        val since = base.plusSeconds(10 * 60)
        val existing = entry(1)
        val fresh = entry(11)
        // Loading the list that was already there: no bounce.
        assertFalse(BubbleStaging.shouldPulse(emptySet(), listOf(existing), since))
        // A new batch: bounce.
        assertTrue(BubbleStaging.shouldPulse(setOf(existing.id), listOf(fresh, existing), since))
        // Same list again (a summary filled in): no bounce.
        assertFalse(BubbleStaging.shouldPulse(setOf(existing.id, fresh.id), listOf(fresh, existing), since))
        // A batch leaving (delivered / deleted): no bounce.
        assertFalse(BubbleStaging.shouldPulse(setOf(existing.id, fresh.id), listOf(existing), since))
    }

    // endregion

    // region Decisions

    @Test
    fun silentOnlyWithSwitchAndPermission() {
        assertEquals(SilentReceive.Mode.SILENT, SilentReceive.mode(bubbleEnabled = true, canDrawOverlays = true))
        assertEquals(SilentReceive.Mode.RECEIPT, SilentReceive.mode(bubbleEnabled = true, canDrawOverlays = false))
        assertEquals(SilentReceive.Mode.RECEIPT, SilentReceive.mode(bubbleEnabled = false, canDrawOverlays = true))
        assertEquals(SilentReceive.Mode.RECEIPT, SilentReceive.mode(bubbleEnabled = false, canDrawOverlays = false))
        assertTrue(BubbleGate.shouldRun(true, true))
        assertFalse(BubbleGate.shouldRun(true, false))
    }

    @Test
    fun handleVisibilityRespectsAutoHideZeroOverlayAndPanelState() {
        // Auto-hide ON: hidden at 0, visible at >= 1
        assertFalse(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                stagedCount = 0,
                autoHideWhenEmpty = true,
                zeroOverlayMode = false,
            ),
        )
        assertTrue(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                stagedCount = 1,
                autoHideWhenEmpty = true,
                zeroOverlayMode = false,
            ),
        )
        // Auto-hide OFF: visible even at 0
        assertTrue(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                stagedCount = 0,
                autoHideWhenEmpty = false,
                zeroOverlayMode = false,
            ),
        )
        // Zero-overlay mode: always hidden regardless of stagedCount or autoHideWhenEmpty
        assertFalse(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                stagedCount = 5,
                autoHideWhenEmpty = false,
                zeroOverlayMode = true,
            ),
        )
        // Panel open: handle hides while panel is shown
        assertFalse(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                stagedCount = 3,
                autoHideWhenEmpty = true,
                zeroOverlayMode = false,
                panelOpen = true,
            ),
        )
        // Disabled or permission missing: always hidden
        assertFalse(
            BubbleVisibility.shouldShowHandle(
                enabled = false,
                canDrawOverlays = true,
                stagedCount = 3,
                autoHideWhenEmpty = false,
                zeroOverlayMode = false,
            ),
        )
        assertFalse(
            BubbleVisibility.shouldShowHandle(
                enabled = true,
                canDrawOverlays = false,
                stagedCount = 3,
                autoHideWhenEmpty = false,
                zeroOverlayMode = false,
            ),
        )
    }

    @Test
    fun onDemandServiceStaysAliveDuringPanelAndAsyncFill() {
        // Closed panel, no fill running, main switch off -> safe to stop
        assertTrue(
            BubbleVisibility.shouldStopOnDemand(
                onDemandOnly = true,
                enabled = false,
                panelOpen = false,
                fillInProgress = false,
            ),
        )
        // Async fill in progress -> MUST stay alive so scope is not cancelled
        assertFalse(
            BubbleVisibility.shouldStopOnDemand(
                onDemandOnly = true,
                enabled = false,
                panelOpen = false,
                fillInProgress = true,
            ),
        )
        // Panel open (e.g. reopened on NO_TARGET) -> stay alive
        assertFalse(
            BubbleVisibility.shouldStopOnDemand(
                onDemandOnly = true,
                enabled = false,
                panelOpen = true,
                fillInProgress = false,
            ),
        )
        // Main switch enabled -> never stop on demand
        assertFalse(
            BubbleVisibility.shouldStopOnDemand(
                onDemandOnly = true,
                enabled = true,
                panelOpen = false,
                fillInProgress = false,
            ),
        )
        assertFalse(
            BubbleVisibility.shouldStopOnDemand(
                onDemandOnly = false,
                enabled = false,
                panelOpen = false,
                fillInProgress = false,
            ),
        )
    }

    @Test
    fun silentStepsFollowTheReceipt() {
        assertEquals(SilentReceive.Step.WAIT, SilentReceive.step(null))
        assertEquals(SilentReceive.Step.WAIT, SilentReceive.step(ReceiptUiState.Importing(collect = true)))
        val saved = ReceiptUiState.Saved(
            batchId = UUID.randomUUID(),
            collect = false,
            itemNames = listOf("a.txt"),
            byteCount = 1,
            messageCount = null,
            attachmentCount = null,
            isWeChatFormat = false,
            hasNonWeChatArchive = false,
            first = null,
            last = null,
        )
        assertEquals(SilentReceive.Step.FINISH, SilentReceive.step(saved))
        assertEquals(SilentReceive.Step.FINISH, SilentReceive.step(saved.copy(collect = true, collectedBatchNumber = 3)))
        assertEquals(SilentReceive.Step.FAIL, SilentReceive.step(ReceiptUiState.NotSaved(ReceiveFailure.EmptyShare, collect = false)))
    }

    @Test
    fun switchAsksForPermissionOnlyWhenMissing() {
        assertEquals(BubbleToggle.Action.ENABLE, BubbleToggle.onSwitch(turnOn = true, canDrawOverlays = true))
        assertEquals(BubbleToggle.Action.REQUEST_PERMISSION, BubbleToggle.onSwitch(turnOn = true, canDrawOverlays = false))
        assertEquals(BubbleToggle.Action.DISABLE, BubbleToggle.onSwitch(turnOn = false, canDrawOverlays = true))
        assertEquals(BubbleToggle.Action.DISABLE, BubbleToggle.onSwitch(turnOn = false, canDrawOverlays = false))
    }

    @Test
    fun returningFromThePermissionPage() {
        assertEquals(BubbleToggle.Action.ENABLE, BubbleToggle.onReturn(awaitingPermission = true, canDrawOverlays = true))
        assertNull(BubbleToggle.onReturn(awaitingPermission = true, canDrawOverlays = false))
        // Not waiting: an ordinary resume never turns the bubble on.
        assertNull(BubbleToggle.onReturn(awaitingPermission = false, canDrawOverlays = true))
    }

    @Test
    fun xiaomiFamilyIsRecognised() {
        assertTrue(BubbleToggle.isXiaomi("Xiaomi"))
        assertTrue(BubbleToggle.isXiaomi("XIAOMI", "Redmi"))
        assertTrue(BubbleToggle.isXiaomi("unknown", "redmi"))
        assertTrue(BubbleToggle.isXiaomi("POCO"))
        assertFalse(BubbleToggle.isXiaomi("samsung", "samsung"))
        assertFalse(BubbleToggle.isXiaomi(null, null))
    }

    // endregion
}

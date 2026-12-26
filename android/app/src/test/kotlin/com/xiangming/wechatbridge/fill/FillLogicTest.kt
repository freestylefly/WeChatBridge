package com.xiangming.wechatbridge.fill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillLogicTest {
    private val own = "com.xiangming.wechatbridge"

    private fun window(pkg: String?, layer: Int, app: Boolean = true, focused: Boolean = false, active: Boolean = false) =
        WindowFacts(isApplication = app, packageName = pkg, layer = layer, focused = focused, active = active)

    private fun node(
        top: Int,
        bottom: Int,
        left: Int = 0,
        right: Int = 1000,
        editable: Boolean = true,
        visible: Boolean = true,
        enabled: Boolean = true,
        focused: Boolean = false,
    ) = NodeFacts(editable, visible, enabled, focused, left, top, right, bottom)

    // region Window

    @Test
    fun windowSkipsOwnSystemUiAndNonApplicationWindows() {
        val windows = listOf(
            window(own, 10),
            window(FillWindowRule.SYSTEM_UI, 9),
            window("com.example.keyboard", 8, app = false),
            window("com.larus.nova", 2),
        )
        assertEquals(3, FillWindowRule.pick(windows, own))
    }

    @Test
    fun windowPrefersFocusedThenActiveThenTopLayer() {
        val a = window("com.a", 1)
        val b = window("com.b", 5)
        assertEquals(1, FillWindowRule.pick(listOf(a, b), own))
        assertEquals(0, FillWindowRule.pick(listOf(a.copy(active = true), b), own))
        assertEquals(1, FillWindowRule.pick(listOf(a.copy(active = true), b.copy(focused = true)), own))
    }

    @Test
    fun noWindowWhenOnlyOursOrUnknown() {
        assertNull(FillWindowRule.pick(emptyList(), own))
        assertNull(FillWindowRule.pick(listOf(window(own, 3), window(null, 2)), own))
    }

    // endregion

    // region Target

    @Test
    fun focusedEditableWins() {
        val target = FillTargetRule.choose(node(0, 10, focused = true), node(20, 30), listOf(node(40, 50)))
        assertEquals(FillTarget.Focused, target)
    }

    @Test
    fun focusedButNotEditableFallsBackToRemembered() {
        val target = FillTargetRule.choose(node(0, 10, editable = false, focused = true), node(20, 30), listOf(node(40, 50)))
        assertEquals(FillTarget.Remembered, target)
    }

    @Test
    fun rememberedMustStillBeUsable() {
        val target = FillTargetRule.choose(null, node(20, 30, visible = false), listOf(node(40, 50)))
        assertEquals(FillTarget.Scanned(0), target)
    }

    @Test
    fun singleScannedBoxIsUsed() {
        assertEquals(FillTarget.Scanned(1), FillTargetRule.choose(null, null, listOf(node(0, 10, editable = false), node(1800, 1900))))
    }

    @Test
    fun severalScannedBoxesPickTheLowest() {
        // A search box at the top, the chat input at the bottom.
        val scanned = listOf(node(100, 180), node(2000, 2150), node(900, 1000))
        assertEquals(1, FillTargetRule.pickScanned(scanned))
    }

    @Test
    fun severalScannedBoxesPreferAFocusedOne() {
        val scanned = listOf(node(100, 180, focused = true), node(2000, 2150))
        assertEquals(0, FillTargetRule.pickScanned(scanned))
    }

    @Test
    fun sameBottomTiesGoToTheWiderBox() {
        val scanned = listOf(node(2000, 2150, left = 0, right = 300), node(2000, 2150, left = 0, right = 900))
        assertEquals(1, FillTargetRule.pickScanned(scanned))
    }

    @Test
    fun hiddenDisabledOrEmptyBoxesAreSkipped() {
        val scanned = listOf(
            node(2000, 2150, visible = false),
            node(1900, 2000, enabled = false),
            node(1800, 1800),
            node(100, 200),
        )
        assertEquals(3, FillTargetRule.pickScanned(scanned))
        assertEquals(FillTarget.None, FillTargetRule.choose(null, null, scanned.take(3)))
        assertEquals(FillTarget.None, FillTargetRule.choose(null, null, emptyList()))
    }

    @Test
    fun passwordBoxesAreNeverTargets() {
        val password = node(2000, 2150, focused = true).copy(password = true)
        assertEquals(FillTarget.Scanned(1), FillTargetRule.choose(password, password, listOf(password, node(100, 200))))
        assertNull(FillTargetRule.pickScanned(listOf(password)))
    }

    // endregion

    // region Shielded & Placeholder

    private fun placeholder(
        text: String,
        top: Int = 2092,
        bottom: Int = 2206,
        left: Int = 33,
        right: Int = 1047,
        clickable: Boolean = true,
        visible: Boolean = true,
        enabled: Boolean = true,
    ) = PlaceholderFacts(text, clickable, visible, enabled, left, top, right, bottom)

    @Test
    fun shieldedWindowMatchesZeroChildRootAndBlankFocus() {
        assertTrue(FillWindowTree.isShielded(0, null))
        val wechatBlankFocus = NodeFacts(
            editable = false,
            visible = false,
            enabled = false,
            focused = false,
            left = 0,
            top = 0,
            right = 0,
            bottom = 0,
        )
        assertTrue(FillWindowTree.isShielded(0, wechatBlankFocus))
        assertFalse(FillWindowTree.isShielded(1, null))
        assertFalse(FillWindowTree.isShielded(0, node(1900, 2000, focused = true)))
    }

    @Test
    fun placeholderPicksQwenCollapsedInputBar() {
        val candidates = listOf(
            placeholder("语音输入", left = 55, right = 166, top = 2108, bottom = 2206),
            placeholder("发消息或按住说话...", left = 33, right = 1047, top = 2092, bottom = 2206),
            placeholder("扫一扫", left = 803, right = 914, top = 2108, bottom = 2206),
        )
        assertEquals(1, FillPlaceholderRule.pick(candidates, windowBottom = 2340))
    }

    @Test
    fun placeholderSkipsTopHalfButtonsAndUnusableNodes() {
        val candidates = listOf(
            placeholder("发消息", top = 120, bottom = 220),
            placeholder("发送", left = 33, right = 1047),
            placeholder("发消息", clickable = false),
            placeholder("发消息", visible = false),
            placeholder("发消息", enabled = false),
            placeholder("发消息", left = 100, right = 200, top = 2092, bottom = 2206),
            placeholder("AI生图"),
        )
        assertNull(FillPlaceholderRule.pick(candidates, windowBottom = 2340))
    }

    @Test
    fun placeholderPrefersLowestThenWidest() {
        val candidates = listOf(
            placeholder("随便问点什么", top = 1600, bottom = 1700),
            placeholder("发消息...", top = 2092, bottom = 2206, left = 200, right = 800),
            placeholder("发消息或按住说话...", top = 2092, bottom = 2206, left = 33, right = 1047),
        )
        assertEquals(2, FillPlaceholderRule.pick(candidates, windowBottom = 2340))
    }

    // endregion

    // region Text

    @Test
    fun emptyBoxTakesTheTextAsIs() {
        val r = FillText.compute("", false, null, -1, -1, "聊天记录")
        assertEquals(Insertion("聊天记录", 4, 0), r)
    }

    @Test
    fun hintOnlyCountsAsEmpty() {
        assertEquals("abc", FillText.compute("发消息…", true, "发消息…", 0, 0, "abc").text)
        // Some boxes report the hint as text without saying so.
        assertEquals("abc", FillText.compute("发消息…", false, "发消息…", 4, 4, "abc").text)
        assertEquals("abc", FillText.compute(null, false, null, 3, 3, "abc").text)
    }

    @Test
    fun noCursorAppendsAtTheEndOnANewLine() {
        val r = FillText.compute("帮我总结", false, null, -1, -1, "记录")
        assertEquals("帮我总结\n记录", r.text)
        assertEquals(r.text.length, r.cursor)
        assertEquals(5, r.insertedAt)
    }

    @Test
    fun noExtraLineBreakAfterWhitespace() {
        assertEquals("问题\n记录", FillText.compute("问题\n", false, null, 3, 3, "记录").text)
        assertEquals("问题 记录", FillText.compute("问题 ", false, null, 3, 3, "记录").text)
    }

    @Test
    fun insertsAtTheCursorKeepingTheRest() {
        val r = FillText.compute("前后", false, null, 1, 1, "X")
        assertEquals("前\nX后", r.text)
        assertEquals(3, r.cursor)
    }

    @Test
    fun cursorAtStartNeedsNoLineBreak() {
        val r = FillText.compute("后面", false, null, 0, 0, "X")
        assertEquals("X后面", r.text)
        assertEquals(1, r.cursor)
    }

    @Test
    fun selectionIsReplacedEvenWhenReversed() {
        assertEquals("ab\nX", FillText.compute("ab cd", false, null, 5, 2, "X").text)
        val r = FillText.compute("abcdef", false, null, 4, 2, "X")
        assertEquals("ab\nXef", r.text)
        assertEquals(4, r.cursor)
    }

    @Test
    fun outOfRangeSelectionIsClamped() {
        assertEquals("ab\nX", FillText.compute("ab", false, null, 9, 12, "X").text)
    }

    @Test
    fun verifyDetectsUnchangedTruncatedAndOk() {
        assertEquals(FillText.Check.OK, FillText.verify("", "abc", "abc"))
        assertEquals(FillText.Check.UNCHANGED, FillText.verify("", "abc", ""))
        assertEquals(FillText.Check.UNCHANGED, FillText.verify("q", "q\nabc", "q"))
        assertEquals(FillText.Check.TRUNCATED, FillText.verify("", "a".repeat(100), "a".repeat(50)))
        // Trimming a trailing line break is not a cut.
        assertEquals(FillText.Check.OK, FillText.verify("", "abc\n", "abc"))
        assertEquals(FillText.Check.UNCHANGED, FillText.verify("", "abc", null))
    }

    // endregion

    // region Setting

    private val cls = "com.xiangming.wechatbridge.fill.FillAccessibilityService"

    @Test
    fun settingContainsTheServiceInFullOrShortForm() {
        assertTrue(FillServiceSetting.contains("$own/$cls", own, cls))
        assertTrue(FillServiceSetting.contains("com.other/.A:$own/.fill.FillAccessibilityService", own, cls))
        assertTrue(FillServiceSetting.contains(" com.other/com.other.A : $own/$cls ", own, cls))
    }

    @Test
    fun settingWithoutTheServiceIsOff() {
        assertFalse(FillServiceSetting.contains(null, own, cls))
        assertFalse(FillServiceSetting.contains("", own, cls))
        assertFalse(FillServiceSetting.contains("com.other/.A", own, cls))
        assertFalse(FillServiceSetting.contains("$own/.bubble.BubbleService", own, cls))
        assertFalse(FillServiceSetting.contains("$own.debug/$cls", own, cls))
        assertFalse(FillServiceSetting.contains("$own/:/$cls", own, cls))
    }

    // endregion
}

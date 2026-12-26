package com.xiangming.wechatbridge.fill

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.getSystemService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * 「一键填入」: puts a staged batch's text into the input box of the app in
 * front (豆包, 千问, 元宝, ChatGPT…) at the cursor, and never sends: no button
 * is clicked, no Enter is pressed.
 *
 * Only acts when the bubble panel's 「填入」 calls [fill]. The one event it
 * listens to (a view taking focus) is used to remember which editable box was
 * focused last, as a node reference; no node text is read, kept or logged
 * outside [fill], and nothing leaves the device.
 */
class FillAccessibilityService : AccessibilityService() {
    /** The editable box that last took focus in another app. */
    @Volatile
    private var lastFocused: AccessibilityNodeInfo? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED) return
        if (event.packageName?.toString() == packageName) return
        val source = runCatching { event.source }.getOrNull() ?: return
        if (isEditableCandidate(source) && !source.isPassword) lastFocused = source
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        if (current?.get() === this) current = null
        lastFocused = null
    }

    /**
     * Finds the input box (waiting [settle] ms first for the panel to go and
     * focus to come back; expanding a collapsed fake input bar if present, or
     * retrying once) and inserts [text]. When the foreground app hides its
     * accessibility tree (e.g. WeChat 8.0+), copies [text] to the clipboard so
     * the user can paste right away without reopening the panel.
     */
    suspend fun fill(text: String, settle: Long = SETTLE_MS): FillOutcome = withContext(Dispatchers.Default) {
        delay(settle)
        var search = runCatching { searchTarget() }.getOrDefault(TargetSearch.NoWindow)
        if (search is TargetSearch.NoEditable) {
            val clicked = runCatching { expandPlaceholder(search.root, search.windowBottom) }.getOrDefault(false)
            if (clicked) {
                delay(EXPAND_MS)
                search = runCatching { searchTarget() }.getOrDefault(TargetSearch.NoWindow)
            }
        }
        if (search is TargetSearch.NoWindow || search is TargetSearch.NoEditable) {
            delay(RETRY_MS)
            search = runCatching { searchTarget() }.getOrDefault(TargetSearch.NoWindow)
        }
        when (val result = search) {
            is TargetSearch.Found -> {
                if (result.needsFocus) focusAndSettle(result.node)
                runCatching { insert(result.node, text) }.getOrDefault(FillOutcome.FAILED)
            }
            TargetSearch.Shielded -> {
                if (copyToClipboard(text)) FillOutcome.COPIED_ONLY else FillOutcome.FAILED
            }
            TargetSearch.NoWindow, is TargetSearch.NoEditable -> FillOutcome.NO_TARGET
        }
    }

    // region Finding the box

    private sealed interface TargetSearch {
        data class Found(val node: AccessibilityNodeInfo, val needsFocus: Boolean) : TargetSearch
        data class NoEditable(val root: AccessibilityNodeInfo, val windowBottom: Int) : TargetSearch
        data object Shielded : TargetSearch
        data object NoWindow : TargetSearch
    }

    private fun searchTarget(): TargetSearch {
        val all = windows.orEmpty()
        val roots = all.map { runCatching { it.root }.getOrNull() }
        val windowFacts = all.mapIndexed { i, w ->
            WindowFacts(
                isApplication = w.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                packageName = roots[i]?.packageName?.toString(),
                layer = w.layer,
                focused = w.isFocused,
                active = w.isActive,
            )
        }
        val index = FillWindowRule.pick(windowFacts, packageName) ?: return TargetSearch.NoWindow
        val window = all[index]
        val root = roots[index] ?: return TargetSearch.NoWindow

        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?.takeIf { it.windowId == window.id }
        val focusedFacts = focused?.let(::facts)
        if (FillWindowTree.isShielded(root.childCount, focusedFacts)) {
            return TargetSearch.Shielded
        }

        val remembered = lastFocused?.takeIf { it.windowId == window.id && runCatching { it.refresh() }.getOrDefault(false) }
        val scanned = if (focusedFacts?.editable == true) emptyList() else editables(root)
        return when (val target = FillTargetRule.choose(focusedFacts, remembered?.let(::facts), scanned.map(::facts))) {
            FillTarget.Focused -> TargetSearch.Found(focused!!, needsFocus = false)
            FillTarget.Remembered -> TargetSearch.Found(remembered!!, needsFocus = true)
            is FillTarget.Scanned -> TargetSearch.Found(scanned[target.index], needsFocus = true)
            FillTarget.None -> {
                val bounds = Rect().also(window::getBoundsInScreen)
                TargetSearch.NoEditable(root, bounds.bottom)
            }
        }
    }

    /** Editable nodes in the window, breadth first, capped so a huge tree cannot stall us. */
    private fun editables(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val found = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (isEditableCandidate(node)) found += node
            for (i in 0 until node.childCount) runCatching { node.getChild(i) }.getOrNull()?.let(queue::add)
        }
        return found
    }

    /**
     * Some chat apps (e.g. 千问) show a non-editable placeholder bar at the bottom
     * and only mount their real `EditText` after the user taps it. Finds and
     * taps such a bar if present.
     */
    private fun expandPlaceholder(root: AccessibilityNodeInfo, windowBottom: Int): Boolean {
        val candidates = ArrayList<Pair<AccessibilityNodeInfo, PlaceholderFacts>>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val label = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
            if (label.isNotBlank() && node.isVisibleToUser && node.isEnabled) {
                val clickTarget = findClickableSelfOrAncestor(node)
                if (clickTarget != null) {
                    val r = Rect().also(clickTarget::getBoundsInScreen)
                    candidates += clickTarget to PlaceholderFacts(
                        text = label,
                        clickable = clickTarget.isClickable,
                        visible = clickTarget.isVisibleToUser,
                        enabled = clickTarget.isEnabled,
                        left = r.left,
                        top = r.top,
                        right = r.right,
                        bottom = r.bottom,
                    )
                }
            }
            for (i in 0 until node.childCount) runCatching { node.getChild(i) }.getOrNull()?.let(queue::add)
        }
        val picked = FillPlaceholderRule.pick(candidates.map { it.second }, windowBottom) ?: return false
        return candidates[picked].first.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findClickableSelfOrAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < MAX_ANCESTOR_DEPTH) {
            if (cur.isClickable && cur.isEnabled && cur.isVisibleToUser) return cur
            cur = runCatching { cur.parent }.getOrNull()
            depth++
        }
        return null
    }

    private fun isEditableCandidate(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    private fun facts(node: AccessibilityNodeInfo): NodeFacts {
        val r = Rect().also(node::getBoundsInScreen)
        return NodeFacts(
            editable = isEditableCandidate(node),
            visible = node.isVisibleToUser,
            enabled = node.isEnabled,
            focused = node.isFocused,
            left = r.left,
            top = r.top,
            right = r.right,
            bottom = r.bottom,
            password = node.isPassword,
        )
    }

    /** Focus (or, if focusing is refused, tap) the box and give it a beat to settle before writing. */
    private suspend fun focusAndSettle(node: AccessibilityNodeInfo) {
        runCatching { node.refresh() }
        if (node.isFocused) return
        val focused = node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!focused) node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        delay(FOCUS_MS)
        runCatching { node.refresh() }
    }

    // endregion

    // region Writing

    private suspend fun insert(node: AccessibilityNodeInfo, text: String): FillOutcome {
        val before = contentOf(node)
        val insertion = FillText.compute(
            current = node.text,
            showingHint = node.isShowingHintText,
            hint = node.hintText,
            selectionStart = node.textSelectionStart,
            selectionEnd = node.textSelectionEnd,
            insert = text,
        )
        val set = node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, insertion.text)
            },
        )
        if (set) {
            delay(VERIFY_MS)
            node.refresh()
            when (FillText.verify(before, insertion.text, contentOf(node))) {
                FillText.Check.OK -> {
                    select(node, insertion.cursor)
                    return FillOutcome.FILLED
                }
                FillText.Check.TRUNCATED -> {
                    select(node, contentOf(node).length)
                    return FillOutcome.TRUNCATED
                }
                FillText.Check.UNCHANGED -> Unit
            }
        }
        return paste(node, text)
    }

    /** The box's real content: empty while only its hint shows. */
    private fun contentOf(node: AccessibilityNodeInfo): String =
        if (node.isShowingHintText) "" else node.text?.toString().orEmpty()

    private fun select(node: AccessibilityNodeInfo, cursor: Int) {
        node.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            },
        )
    }

    /** The box refused `SET_TEXT`: put the text on the clipboard and paste it at the cursor. */
    private suspend fun paste(node: AccessibilityNodeInfo, text: String): FillOutcome {
        if (!copyToClipboard(text)) return FillOutcome.FAILED
        focusAndSettle(node)
        return if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) FillOutcome.PASTED else FillOutcome.COPIED_ONLY
    }

    private suspend fun copyToClipboard(text: String): Boolean {
        val clipboard = getSystemService<ClipboardManager>() ?: return false
        return withContext(Dispatchers.Main) {
            runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text)) }.isSuccess
        }
    }

    // endregion

    companion object {
        private const val SETTLE_MS = 200L
        private const val EXPAND_MS = 350L
        private const val RETRY_MS = 300L
        private const val FOCUS_MS = 120L
        private const val VERIFY_MS = 120L
        private const val MAX_NODES = 3000
        private const val MAX_ANCESTOR_DEPTH = 4
        private const val CLIP_LABEL = "WeChatBridge"

        @Volatile
        private var current: WeakReference<FillAccessibilityService>? = null

        /** The connected service in this process, if the user turned it on. */
        val running: FillAccessibilityService? get() = current?.get()
    }
}

/** What [FillAccessibilityService.fill] did; the bubble turns it into a toast. */
enum class FillOutcome {
    FILLED,

    /** Written, but the box kept less than it was given (a length limit). */
    TRUNCATED,

    /** `SET_TEXT` refused; pasted from the clipboard instead. */
    PASTED,

    /** Paste refused or the app hides its accessibility tree; text is on the clipboard for a long-press paste. */
    COPIED_ONLY,

    NO_TARGET,
    FAILED,
}

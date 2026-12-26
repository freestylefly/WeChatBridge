package com.xiangming.wechatbridge.fill

/**
 * The testable half of 「一键填入」: which window and which input box to fill,
 * what the box holds afterwards, whether the write took, and whether the
 * accessibility service is turned on. No Android types; the service feeds in
 * plain facts read from `AccessibilityWindowInfo` / `AccessibilityNodeInfo`.
 * None of these keep or log any text they are given.
 */

/** One window from `AccessibilityService.getWindows()`. */
data class WindowFacts(
    val isApplication: Boolean,
    val packageName: String?,
    val layer: Int,
    val focused: Boolean,
    val active: Boolean,
)

object FillWindowRule {
    const val SYSTEM_UI = "com.android.systemui"

    /**
     * The window whose input box to fill: an application window that is not
     * ours and not System UI. With several (split screen, a dialog over an
     * app), the one holding input focus, else the active one, else the
     * top-most layer. Returns its index in [windows], or null.
     */
    fun pick(windows: List<WindowFacts>, ownPackage: String): Int? {
        val candidates = windows.indices.filter { i ->
            val w = windows[i]
            w.isApplication && w.packageName != null && w.packageName != ownPackage && w.packageName != SYSTEM_UI
        }
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { windows[it].focused }
            ?: candidates.firstOrNull { windows[it].active }
            ?: candidates.maxByOrNull { windows[it].layer }
    }
}

/** One node in the target window, as far as choosing an input box goes. */
data class NodeFacts(
    val editable: Boolean,
    val visible: Boolean,
    val enabled: Boolean,
    val focused: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val password: Boolean = false,
) {
    val hasArea: Boolean get() = right > left && bottom > top

    /** Something a user could type into right now. Never a password box. */
    val usable: Boolean get() = editable && !password && visible && enabled && hasArea
}

/**
 * A non-editable clickable bar at the bottom of a chat app (e.g. 千问's
 * "发消息或按住说话...") that mounts a real `EditText` only after being tapped.
 */
data class PlaceholderFacts(
    val text: String,
    val clickable: Boolean,
    val visible: Boolean,
    val enabled: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val hasArea: Boolean get() = width > 0 && height > 0
}

object FillWindowTree {
    /**
     * Whether the foreground app hides its accessibility hierarchy from
     * non-screen-reader services (e.g. WeChat 8.0+ returns a 0-child root and
     * a blank, invisible focus node). Retrying will not reveal an input box,
     * so the service should fall back to clipboard copy right away.
     */
    fun isShielded(rootChildCount: Int, focused: NodeFacts?): Boolean =
        rootChildCount <= 0 && (focused == null || (!focused.editable && !focused.visible && !focused.hasArea))
}

object FillPlaceholderRule {
    private val CUES = listOf(
        "发消息",
        "按住说话",
        "输入",
        "问千问",
        "问豆包",
        "问元宝",
        "问我",
        "说点什么",
        "随便问",
        "聊点什么",
        "写消息",
        "message",
        "ask ",
        "ask anything",
        "type a",
    )

    private val EXCLUDED = setOf(
        "发送",
        "语音输入",
        "扫一扫",
        "添加附件",
        "send",
    )

    /**
     * Picks a bottom fake-input trigger to tap so the app mounts its real
     * `EditText`. Requires a wide, visible, clickable node in the lower half
     * of the window whose text contains a chat-input prompt cue.
     */
    fun pick(candidates: List<PlaceholderFacts>, windowBottom: Int): Int? {
        if (windowBottom <= 0) return null
        val minTop = (windowBottom * 0.55f).toInt()
        val usable = candidates.indices.filter { i ->
            val n = candidates[i]
            if (!n.clickable || !n.visible || !n.enabled || !n.hasArea) return@filter false
            if (n.top < minTop) return@filter false
            if (n.width < n.height * 2) return@filter false
            val label = n.text.trim()
            if (label.isEmpty()) return@filter false
            val lower = label.lowercase()
            if (lower in EXCLUDED) return@filter false
            CUES.any { lower.contains(it) }
        }
        if (usable.isEmpty()) return null
        return usable.maxWithOrNull(compareBy<Int>({ candidates[it].bottom }, { candidates[it].width }))
    }
}

/** Where the text goes, in the order [FillTargetRule.choose] tries. */
sealed interface FillTarget {
    /** `findFocus(FOCUS_INPUT)` in the window, and it is editable. */
    data object Focused : FillTarget

    /** The editable box that last took focus (remembered from a focus event), still in the window. */
    data object Remembered : FillTarget

    /** Found by walking the window; [index] into the scanned list. Focus it before writing. */
    data class Scanned(val index: Int) : FillTarget

    data object None : FillTarget
}

object FillTargetRule {
    fun choose(focused: NodeFacts?, remembered: NodeFacts?, scanned: List<NodeFacts>): FillTarget {
        if (focused != null && focused.editable && !focused.password && focused.visible) return FillTarget.Focused
        if (remembered != null && remembered.usable) return FillTarget.Remembered
        return pickScanned(scanned)?.let { FillTarget.Scanned(it) } ?: FillTarget.None
    }

    /**
     * Among the editable boxes found by walking the window: exactly one, that
     * one; several, a focused one if any, else the lowest on screen (a chat
     * input sits at the bottom), ties to the wider box.
     */
    fun pickScanned(scanned: List<NodeFacts>): Int? {
        val usable = scanned.indices.filter { scanned[it].usable }
        if (usable.isEmpty()) return null
        if (usable.size == 1) return usable.single()
        usable.firstOrNull { scanned[it].focused }?.let { return it }
        return usable.maxWithOrNull(compareBy<Int>({ scanned[it].bottom }, { scanned[it].right - scanned[it].left }))
    }
}

/** The box's new content and where the cursor goes. */
data class Insertion(val text: String, val cursor: Int, val insertedAt: Int)

object FillText {
    /**
     * The box's content after inserting [insert] at the cursor, replacing the
     * selection if there is one. A box only showing its hint (or text equal
     * to its hint) counts as empty. No cursor (-1) means the end. When the
     * box already holds text and the character before the insertion point is
     * not whitespace, a line break goes first, so a question typed first stays
     * on its own line.
     */
    fun compute(
        current: CharSequence?,
        showingHint: Boolean,
        hint: CharSequence?,
        selectionStart: Int,
        selectionEnd: Int,
        insert: String,
    ): Insertion {
        val existing = when {
            current == null || showingHint -> ""
            hint != null && hint.isNotEmpty() && current.toString() == hint.toString() -> ""
            else -> current.toString()
        }
        val (start, end) = if (selectionStart < 0 || selectionEnd < 0 || existing.isEmpty()) {
            existing.length to existing.length
        } else {
            val a = selectionStart.coerceIn(0, existing.length)
            val b = selectionEnd.coerceIn(0, existing.length)
            minOf(a, b) to maxOf(a, b)
        }
        val prefix = existing.substring(0, start)
        val suffix = existing.substring(end)
        val separator = if (prefix.isNotEmpty() && !prefix.last().isWhitespace()) "\n" else ""
        val at = prefix.length + separator.length
        return Insertion(prefix + separator + insert + suffix, at + insert.length, at)
    }

    enum class Check { OK, TRUNCATED, UNCHANGED }

    /**
     * After `ACTION_SET_TEXT` reported success: did the box take it? Content
     * still equal to what was there before means it did not (fall back to
     * paste); clearly shorter than expected means a length limit cut it.
     * A couple of characters of slack for boxes that trim or normalize.
     */
    fun verify(before: String, expected: String, after: CharSequence?): Check {
        val now = after?.toString() ?: ""
        if (now == expected) return Check.OK
        if (now == before && expected != before) return Check.UNCHANGED
        return if (now.length + TRUNCATION_SLACK < expected.length) Check.TRUNCATED else Check.OK
    }

    const val TRUNCATION_SLACK = 2
}

object FillServiceSetting {
    /**
     * Whether `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` ([setting], a
     * `:`-separated list of flattened component names, short `.Class` form
     * allowed) contains [packageName]/[className].
     */
    fun contains(setting: String?, packageName: String, className: String): Boolean {
        if (setting.isNullOrBlank()) return false
        return setting.split(':').any { raw ->
            val entry = raw.trim()
            val slash = entry.indexOf('/')
            if (slash <= 0 || slash == entry.length - 1) return@any false
            val pkg = entry.substring(0, slash)
            val cls = entry.substring(slash + 1).let { if (it.startsWith('.')) pkg + it else it }
            pkg.equals(packageName, ignoreCase = true) && cls.equals(className, ignoreCase = true)
        }
    }
}

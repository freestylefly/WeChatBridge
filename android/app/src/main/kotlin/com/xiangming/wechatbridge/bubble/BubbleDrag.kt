package com.xiangming.wechatbridge.bubble

import android.view.WindowManager
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanException
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanner
import com.xiangming.wechatbridge.core.deliver.Evidence
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.ScenePrompt
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import com.xiangming.wechatbridge.core.transcript.BatchInsights
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.SceneStore
import com.xiangming.wechatbridge.deliver.SceneBinding
import java.io.File
import java.time.ZoneId
import com.xiangming.wechatbridge.core.deliver.DeliveryRequest as PlanRequest

/** What a long press on a staged row (or 「全部合并投递」) can drag out. */
sealed interface DragText {
    data class Ready(val text: String) : DragText

    /** Only attachments: nothing readable to drop into an input box. */
    data object NoText : DragText

    /** Over [DeliveryPlanner.INLINE_TEXT_LIMIT], where delivery would send a file instead. */
    data object TooLarge : DragText

    /** Reading the batch failed. */
    data object Failed : DragText
}

/**
 * The text a drag (or the row's copy button) carries: exactly what the
 * delivery panel puts in `EXTRA_TEXT` on the inline-text route — the scene
 * prompt, a blank line, then [DeliveryPlanner]'s inline body (one transcript,
 * several merged by time, or a shared text / link note as it is).
 */
object BubbleDragText {
    /**
     * A text-only target for [DeliveryPlanner]: inline text, no images. Never
     * shown or sent to; it only selects the route.
     */
    internal val TEXT_ONLY = TargetProfile(
        id = "bubble-drag",
        displayNameKey = null,
        kind = TargetKind.CHOOSER,
        formats = listOf(DeliveryFormat.INLINE_TEXT),
        formatEvidence = Evidence.DECLARED,
    )

    /**
     * Known to hold nothing readable: summarized as plain files (no
     * transcript) and no shared text / link note. A batch not summarized yet
     * is not judged here; [build] finds out.
     */
    fun isTextless(entry: RelayEntry): Boolean {
        if (entry.batch.items.isEmpty()) return true
        val summary = entry.summary ?: return false
        if (summary.kind != RelaySummary.Kind.FILES) return false
        return entry.batch.items.none { it.contentType == ShareOrigin.NOTE_CONTENT_TYPE }
    }

    /** Every one textless: say so without starting a drag. */
    fun allTextless(entries: List<RelayEntry>): Boolean = entries.all(::isTextless)

    /** 「全部合并投递」's order: oldest first, as [BubbleStaging.mergeIds]. */
    fun mergeOrder(staged: List<RelayEntry>): List<RelayEntry> = staged.sortedBy { it.batch.createdAt }

    /** The delivery panel's `EXTRA_TEXT`: prompt (trimmed, if any), a blank line, the body. */
    fun join(prompt: String?, body: String): String =
        listOfNotNull(prompt?.trim()?.takeIf { it.isNotEmpty() }, body).joinToString("\n\n")

    /** Chat records get a scene prompt; texts and links go as they are. */
    internal fun isChat(entries: List<RelayEntry>, insights: BatchInsights): Boolean =
        entries.any { it.summary?.kind == RelaySummary.Kind.CHAT } ||
            (entries.any { it.summary == null } && insights.senders.isNotEmpty())

    /**
     * The scene prompt the delivery panel would open with for [entries]:
     * [SceneBinding.open] on the chat name or summary title and the speakers,
     * falling back to the default scene; then `ScenePrompt.render` with the
     * group's last summary boundary. Blocking (reads the scene files).
     */
    internal fun prompt(entries: List<RelayEntry>, scenes: SceneStore, insights: BatchInsights, zone: ZoneId): String? {
        val snapshot = scenes.current()
        val chatName = entries.firstNotNullOfOrNull { it.batch.chatName }
        val title = entries.mapNotNull { it.summary }.firstOrNull { it.kind == RelaySummary.Kind.CHAT }?.title
        val opening = SceneBinding(scenes).open(chatName, title, snapshot.settings, snapshot.memories, insights.senders)
        val scene = opening.resolution.scene ?: return null
        val memory = opening.group.name?.let { snapshot.memories[GroupName.normalize(it)] }
        return ScenePrompt.render(scene, memory?.lastSummaryAt, insights.end, zone = zone)?.trim()?.ifEmpty { null }
    }

    /**
     * Builds the drag text for [entries] (one batch, or the merge in the
     * order given). Textless batches are left out of a merge. Blocking file
     * IO: call on an IO dispatcher. [newWorkDirectory] is a fresh scratch
     * directory, removed again before returning.
     */
    fun build(
        entries: List<RelayEntry>,
        scenes: SceneStore,
        newWorkDirectory: () -> File,
        zone: ZoneId = ZoneId.systemDefault(),
    ): DragText {
        val readable = entries.filterNot(::isTextless)
        if (readable.isEmpty()) return DragText.NoText
        var work: File? = null
        return try {
            val batches = readable.map { it.batch }
            val insights = runCatching { BatchInsights.read(batches.flatMap { b -> b.items.map { it.file } }, zone) }
                .getOrDefault(BatchInsights.EMPTY)
            val prompt = if (isChat(readable, insights)) runCatching { prompt(readable, scenes, insights, zone) }.getOrNull() else null
            val dir = newWorkDirectory().also { work = it }
            val planned = DeliveryPlanner.plan(PlanRequest(batches, TEXT_ONLY, prompt, DeliveryFormat.INLINE_TEXT, zone), dir)
            val body = planned.inlineText
            when {
                body != null -> DragText.Ready(join(prompt, body))
                planned.inlineFellBackToFile -> DragText.TooLarge
                else -> DragText.NoText
            }
        } catch (e: DeliveryPlanException) {
            if (e.reason == DeliveryPlanException.Reason.NO_ARCHIVE) DragText.NoText else DragText.Failed
        } catch (_: Exception) {
            DragText.Failed
        } finally {
            work?.deleteRecursively()
        }
    }
}

/**
 * Window flags while a drag is out: the panel and the ball must let the drop
 * through to the app underneath (not touchable) and must not hold focus, or
 * the target's input box cannot take it. Afterwards the panel takes focus
 * again (back closes it); the ball never does.
 */
object DragWindowFlags {
    private const val DRAG_BITS = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE

    fun flags(current: Int, dragging: Boolean, focusableAtRest: Boolean): Int = when {
        dragging -> current or DRAG_BITS
        focusableAtRest -> current and DRAG_BITS.inv()
        else -> (current and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()) or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }
}

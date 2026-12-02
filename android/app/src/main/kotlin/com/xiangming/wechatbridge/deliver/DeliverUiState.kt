package com.xiangming.wechatbridge.deliver

import com.xiangming.wechatbridge.core.deliver.DeliveryFile
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.FormatChoice
import com.xiangming.wechatbridge.core.deliver.SendHint
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.saf.TreeStatus

/** One tile of the target grid. */
data class TargetOption(
    /** With the user's saved format override already applied. */
    val profile: TargetProfile,
    /** Display name ([DeliverLabels.targetName]). */
    val name: String,
    val installation: Installation,
) {
    val id: String get() = profile.id

    /** Obsidian / folder: written through SAF, not sent (A4.1). */
    val isWriter: Boolean get() = profile.isWriter

    val isInstalled: Boolean get() = installation != Installation.NOT_INSTALLED
}

data class SceneOption(val id: String, val name: String)

/** Why no package could be planned. The UI maps these to text. */
enum class PlanFailure {
    /** A batch has no readable chat text (`DeliveryPlanException.NO_ARCHIVE`, or a parse failure known up front). */
    NO_TRANSCRIPT,

    /** Nothing in the target's chain can be built from these batches, not even the original files. */
    NO_FORMAT,

    /** Copying or unpacking failed (disk full, file gone). */
    IO,
}

/** The preview section. */
sealed interface Preview {
    /** No target chosen (or the batches are still loading). */
    data object Idle : Preview

    data object Planning : Preview

    data class Ready(
        val format: DeliveryFormat,
        /** One Intent per group; the transcript, when it goes as a file, is first in the first. */
        val groups: List<List<DeliveryFile>>,
        /** File names this route leaves out (videos, documents…): 「未随附」. */
        val omitted: List<String>,
        /** The transcript rides in `EXTRA_TEXT` with the first group ([DeliveryFormat.INLINE_TEXT]). */
        val inlineText: Boolean,
        /** Inline text was asked for but was too large, so it goes as a file. */
        val inlineFellBackToFile: Boolean,
    ) : Preview {
        val fileCount: Int get() = groups.sumOf { it.size }
    }

    /** [canSendOriginal]: offer 「改发原始文件」 ([DeliverViewModel.sendOriginal]). */
    data class Failed(val reason: PlanFailure, val canSendOriginal: Boolean) : Preview

    /**
     * Obsidian or folder: written through SAF, not sent. Whether a tree is
     * picked and still granted is [DeliverUiState.folder]; sending is blocked
     * ([SendBlock.NEEDS_FOLDER]) until it is [TreeStatus.GRANTED].
     */
    data class NeedsFolder(val kind: TargetKind) : Preview
}

/** The SAF root of the selected Obsidian / folder target. */
data class FolderState(
    val kind: TargetKind,
    val status: TreeStatus,
    /** The picked root's display name (「写入：<folderName>/<subfolder>」); null when unknown. */
    val folderName: String?,
    /** The folder inside the root the note goes to (`微信流` unless set). */
    val subfolder: String,
)

/** Why writing a note failed. The UI maps these to text. */
enum class WriteFailure {
    /** The grant or the folder is gone: ask to pick it again ([DeliverViewModel.requestFolder]). */
    FOLDER_LOST,

    /** The picker returned a folder the app could not keep access to. */
    NOT_GRANTED,

    /** Nothing readable to write. */
    UNREADABLE,

    /** A write failed and rolling it back left files behind. */
    CLEANUP_FAILED,

    /** Any other provider or disk failure. */
    IO,
}

/** What the last Obsidian / folder write did; shown once, then [DeliverViewModel.consumeFeedback]. */
sealed interface WriteFeedback {
    /** [notes]: tree-relative paths, e.g. `微信流/项目群的聊天.md`. */
    data class Saved(val notes: List<String>, val folderName: String?) : WriteFeedback

    data class Failed(val reason: WriteFailure, val message: String? = null) : WriteFeedback
}

/** Groups handed over so far, out of [total]. */
data class Progress(val sent: Int = 0, val total: Int = 0) {
    val started: Boolean get() = sent > 0
    val complete: Boolean get() = total > 0 && sent >= total

    /** 1-based number of the next group: 「继续发送第 [next]/[total] 组」 once [started]. */
    val next: Int get() = sent + 1

    /** True when the send button should read 「继续发送第 N/M 组」 rather than 「发送」. */
    val isContinuation: Boolean get() = started && !complete
}

/** How the prompt went out with the first group. */
enum class PromptRoute {
    NONE,

    /** In `EXTRA_TEXT` only (clipboard copy failed or unavailable). */
    EXTRA_TEXT,

    /** Clipboard only: the target drops shared text; tell the user to paste. */
    CLIPBOARD,

    /** `EXTRA_TEXT` and the clipboard as backup. */
    BOTH,
}

/** What the last send did; shown once, then [DeliverViewModel.consumeFeedback]. */
sealed interface SendFeedback {
    data class Sent(
        /** 1-based number of the group that just went. */
        val group: Int,
        val total: Int,
        val route: Route,
        val prompt: PromptRoute,
        /** Null when nothing was copied this time (later groups, or no prompt). */
        val clipboard: PromptClipboard.Result?,
        /** Pick / paste lines (`TargetProfile.sendHint`). */
        val hint: SendHint,
        /** `EXTRA_TEXT` was dropped for size. */
        val textDropped: Boolean,
    ) : SendFeedback {
        val allSent: Boolean get() = group >= total
    }

    data class NotInstalled(val packageNames: List<String>) : SendFeedback

    data class Rejected(val reason: RejectReason) : SendFeedback

    data class LaunchFailed(val message: String?) : SendFeedback

    /** The collection could not be frozen for delivery (already delivered or gone); nothing was sent. */
    data object CollectionUnavailable : SendFeedback
}

/** Why [DeliverUiState.canSend] is false. */
enum class SendBlock {
    LOADING,

    /** None of the batch ids is in the relay any more. */
    MISSING_BATCHES,
    NO_TARGET,
    NOT_INSTALLED,
    PLANNING,
    PLAN_FAILED,

    /** Obsidian / folder: see [Preview.NeedsFolder]. */
    NEEDS_FOLDER,
    BUSY,
    ALL_SENT,
}

data class DeliverUiState(
    val loading: Boolean = true,
    val missingBatches: Boolean = false,
    /** > 1: 「合并投递 N 批」. */
    val batchCount: Int = 0,
    /** The chat or group name the scenes and group memory work with; often null on Android. */
    val chatName: String? = null,
    /** Taken once on open: a delivery must not reorder the grid under the user's finger. */
    val targets: List<TargetOption> = emptyList(),
    val selectedTargetId: String? = null,
    /** Enabled scenes; null [sceneId] is 「不带场景」. */
    val scenes: List<SceneOption> = emptyList(),
    val sceneId: String? = null,
    /** Why the scene was preselected (group binding, keyword…). */
    val sceneSource: SceneMatchSource = SceneMatchSource.NONE,
    /** Rendered from the scene; the user may edit it. Blank sends no prompt. */
    val prompt: String = "",
    /** The format choice for the selected target, after the one-off override. */
    val formatChoice: FormatChoice? = null,
    /** One-off format for this delivery only ([DeliverViewModel.chooseFormat]); never saved. */
    val formatOverride: DeliveryFormat? = null,
    val preview: Preview = Preview.Idle,
    val progress: Progress = Progress(),
    val busy: Boolean = false,
    val feedback: SendFeedback? = null,
    /** The batches were recorded as 「已交给 X」 in this panel. */
    val delivered: Boolean = false,
    /** Which group this is (A4.3); [GroupState.needsChoice] offers picking or creating one. */
    val group: GroupState = GroupState(),
    /** Set for Obsidian / folder once the root has been checked; null while checking or for other targets. */
    val folder: FolderState? = null,
    /**
     * One-shot: launch `ActivityResultContracts.OpenDocumentTree` for this
     * kind, then call [DeliverViewModel.onFolderPicked] (null on cancel).
     */
    val folderRequest: TargetKind? = null,
    val writeFeedback: WriteFeedback? = null,
) {
    val selectedTarget: TargetOption? get() = targets.firstOrNull { it.id == selectedTargetId }

    val format: DeliveryFormat? get() = (preview as? Preview.Ready)?.format ?: formatChoice?.format

    /** Intent formats the user can switch to for this delivery. */
    val alternativeFormats: List<DeliveryFormat> get() = formatChoice?.alternatives.orEmpty()

    /**
     * Offer 「改发原始 ZIP / 改发原始文件」: the plan failed but the originals can
     * go, or the plan leaves files out and the ZIP route is available.
     */
    val offersOriginal: Boolean
        get() = when (val p = preview) {
            is Preview.Failed -> p.canSendOriginal
            is Preview.Ready -> p.format != DeliveryFormat.ARCHIVE && p.omitted.isNotEmpty() &&
                formatChoice?.canSwitchToArchive == true && !progress.started
            else -> false
        }

    val sendBlock: SendBlock?
        get() {
            val target = selectedTarget
            return when {
                loading -> SendBlock.LOADING
                missingBatches -> SendBlock.MISSING_BATCHES
                target == null -> SendBlock.NO_TARGET
                !target.isInstalled -> SendBlock.NOT_INSTALLED
                preview is Preview.NeedsFolder && folder?.status != TreeStatus.GRANTED -> SendBlock.NEEDS_FOLDER
                preview is Preview.Planning || preview is Preview.Idle -> SendBlock.PLANNING
                preview is Preview.Failed -> SendBlock.PLAN_FAILED
                busy -> SendBlock.BUSY
                progress.complete -> SendBlock.ALL_SENT
                else -> null
            }
        }

    val canSend: Boolean get() = sendBlock == null
}

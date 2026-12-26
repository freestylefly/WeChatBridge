package com.xiangming.wechatbridge.ui.deliver

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.DeliveryFile
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.FormatChoice
import com.xiangming.wechatbridge.core.deliver.FormatReason
import com.xiangming.wechatbridge.core.deliver.Omitted
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.deliver.DeliverUiState
import com.xiangming.wechatbridge.deliver.Installation
import com.xiangming.wechatbridge.deliver.PlanFailure
import com.xiangming.wechatbridge.deliver.Preview as DeliverPreview
import com.xiangming.wechatbridge.deliver.Progress
import com.xiangming.wechatbridge.deliver.ResourceDeliverLabels
import com.xiangming.wechatbridge.deliver.SceneOption
import com.xiangming.wechatbridge.deliver.TargetOption
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import java.io.File

private fun file(name: String, mime: String) = DeliveryFile(File("/preview/$name"), mime)

private val zip = file("微信聊天记录.zip", "application/zip")
private val txt = file("聊天记录.txt", "text/plain")
private fun jpg(n: Int) = file("IMG_%03d.jpg".format(n), "image/jpeg")

@Composable
private fun previewTargets(): List<TargetOption> {
    val context = LocalContext.current
    return remember {
        val labels = ResourceDeliverLabels(context)
        BuiltInTargets.all.map {
            val installation = when {
                it.kind == TargetKind.CHOOSER -> Installation.NOT_AN_APP
                it.id in setOf("gemini", "deepseek", "minotes") -> Installation.NOT_INSTALLED
                else -> Installation.INSTALLED
            }
            TargetOption(it, labels.targetName(it), installation)
        }
    }
}

private val scenes = listOf(SceneOption("summary", "群聊总结"), SceneOption("todo", "提取待办"))

private fun choice(format: DeliveryFormat, omitted: Omitted = Omitted(), vararg alternatives: DeliveryFormat) =
    FormatChoice(format, FormatReason.DEFAULT, omitted, alternatives.toList())

@Composable
private fun PreviewPanel(state: (List<TargetOption>) -> DeliverUiState) {
    val targets = previewTargets()
    WeChatBridgeTheme {
        DeliverContent(
            state = state(targets),
            snackbarHostState = remember { SnackbarHostState() },
            onBack = {},
            onDone = {},
            onSelectTarget = {},
            onUnavailableTarget = {},
            onSelectScene = {},
            onEditPrompt = {},
            onChooseFormat = {},
            onSendOriginal = {},
            onSend = {},
        )
    }
}

private fun base(targets: List<TargetOption>, selected: String) = DeliverUiState(
    loading = false,
    batchCount = 1,
    targets = targets,
    selectedTargetId = selected,
    scenes = scenes,
    sceneId = "summary",
    sceneSource = SceneMatchSource.LAST_USED,
    prompt = "请总结这段聊天记录的要点，并列出待办。",
)

@Preview(name = "单批 ZIP", showBackground = true, heightDp = 900)
@Composable
private fun SingleZipPreview() = PreviewPanel { targets ->
    base(targets, "claude").copy(
        formatChoice = choice(DeliveryFormat.ARCHIVE, alternatives = arrayOf(DeliveryFormat.TRANSCRIPT_AND_IMAGES, DeliveryFormat.TRANSCRIPT_ONLY)),
        preview = DeliverPreview.Ready(DeliveryFormat.ARCHIVE, listOf(listOf(zip)), emptyList(), inlineText = false, inlineFellBackToFile = false),
        progress = Progress(0, 1),
    )
}

@Preview(name = "合并 TXT+图片", showBackground = true, heightDp = 900)
@Composable
private fun MergedPreview() = PreviewPanel { targets ->
    base(targets, "chatgpt").copy(
        batchCount = 2,
        sceneId = null,
        sceneSource = SceneMatchSource.NONE,
        prompt = "",
        formatChoice = choice(DeliveryFormat.TRANSCRIPT_AND_IMAGES, alternatives = arrayOf(DeliveryFormat.TRANSCRIPT_ONLY, DeliveryFormat.INLINE_TEXT)),
        preview = DeliverPreview.Ready(
            DeliveryFormat.TRANSCRIPT_AND_IMAGES,
            listOf(listOf(txt) + (1..4).map(::jpg)),
            emptyList(),
            inlineText = false,
            inlineFellBackToFile = false,
        ),
        progress = Progress(0, 1),
    )
}

@Preview(name = "有未随附文件", showBackground = true, heightDp = 900)
@Composable
private fun OmittedPreview() = PreviewPanel { targets ->
    base(targets, "doubao").copy(
        formatChoice = choice(
            DeliveryFormat.TRANSCRIPT_AND_IMAGES,
            Omitted(videos = 1, files = 2),
            DeliveryFormat.ARCHIVE,
            DeliveryFormat.TRANSCRIPT_ONLY,
        ),
        preview = DeliverPreview.Ready(
            DeliveryFormat.TRANSCRIPT_AND_IMAGES,
            listOf(listOf(txt, jpg(1), jpg(2))),
            listOf("视频_20260101.mp4", "报告.pdf", "预算.xlsx"),
            inlineText = false,
            inlineFellBackToFile = false,
        ),
        progress = Progress(0, 1),
    )
}

@Preview(name = "分组续发", showBackground = true, heightDp = 1000)
@Composable
private fun ContinuationPreview() = PreviewPanel { targets ->
    base(targets, "qwen").copy(
        delivered = true,
        formatChoice = choice(DeliveryFormat.TRANSCRIPT_AND_IMAGES, alternatives = arrayOf(DeliveryFormat.TRANSCRIPT_ONLY)),
        preview = DeliverPreview.Ready(
            DeliveryFormat.TRANSCRIPT_AND_IMAGES,
            listOf(listOf(txt) + (1..9).map(::jpg), (10..14).map(::jpg), (15..16).map(::jpg)),
            emptyList(),
            inlineText = false,
            inlineFellBackToFile = false,
        ),
        progress = Progress(1, 3),
    )
}

@Preview(name = "需要文件夹", showBackground = true, heightDp = 700)
@Composable
private fun NeedsFolderPreview() = PreviewPanel { targets ->
    base(targets, "obsidian").copy(
        formatChoice = choice(DeliveryFormat.KNOWLEDGE_NOTE),
        preview = DeliverPreview.NeedsFolder(TargetKind.VAULT),
    )
}

@Preview(name = "准备失败", showBackground = true, heightDp = 700)
@Composable
private fun FailedPreview() = PreviewPanel { targets ->
    base(targets, "yuque").copy(
        preview = DeliverPreview.Failed(PlanFailure.NO_TRANSCRIPT, canSendOriginal = true),
    )
}

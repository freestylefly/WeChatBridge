package com.xiangming.wechatbridge.ui.deliver

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.DeliveryFile
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.util.ByteFormat
import com.xiangming.wechatbridge.deliver.DeliverUiState
import com.xiangming.wechatbridge.deliver.PlanFailure
import com.xiangming.wechatbridge.deliver.Preview
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.ErrorRed
import com.xiangming.wechatbridge.ui.theme.KindChatColor
import com.xiangming.wechatbridge.ui.theme.KindFileColor
import com.xiangming.wechatbridge.ui.theme.KindLinkColor
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/** 每组最多列出的文件数，更多的折叠成一行（预览放在可滚动页面里，不用 Lazy 列表）。 */
private const val MAX_FILES_SHOWN = 8
private const val MAX_OMITTED_SHOWN = 6

private enum class PreviewMode { IDLE, PLANNING, READY, FAILED, FOLDER }

private fun Preview.mode(): PreviewMode = when (this) {
    Preview.Idle -> PreviewMode.IDLE
    Preview.Planning -> PreviewMode.PLANNING
    is Preview.Ready -> PreviewMode.READY
    is Preview.Failed -> PreviewMode.FAILED
    is Preview.NeedsFolder -> PreviewMode.FOLDER
}

/**
 * 将投递的内容预览：
 * - 紧凑分段格式切换；
 * - 带文件类型彩色圆角徽章的文件列表；
 * - 选中 Obsidian / 文件夹时通过 AnimatedContent 柔和切换为保存路径预览。
 */
@Composable
internal fun PreviewSection(
    state: DeliverUiState,
    onChooseFormat: (DeliveryFormat?) -> Unit,
    onSendOriginal: () -> Unit,
    modifier: Modifier = Modifier,
    onPickFolder: () -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 紧凑分段格式切换放在上方，方便一眼切换输出形态
        SegmentedFormatSwitcher(state = state, onChooseFormat = onChooseFormat)

        AnimatedContent(
            targetState = state.preview.mode(),
            transitionSpec = {
                (fadeIn(tween(200)) togetherWith fadeOut(tween(140)))
                    .using(SizeTransform(clip = false) { _, _ -> AppMotion.contentSizeSpring() })
            },
            label = "previewModeTransition",
        ) { mode ->
            when (mode) {
                PreviewMode.IDLE -> MutedText(stringResource(R.string.deliver_preview_idle))
                PreviewMode.PLANNING -> Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                    MutedText(stringResource(R.string.deliver_preview_planning))
                }
                PreviewMode.READY -> {
                    val ready = state.preview as? Preview.Ready
                    if (ready != null) {
                        ReadyPreview(state = state, preview = ready, onSendOriginal = onSendOriginal)
                    }
                }
                PreviewMode.FAILED -> {
                    val failed = state.preview as? Preview.Failed
                    if (failed != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = stringResource(failureTextRes(failed.reason)),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (failed.canSendOriginal) {
                                OutlinedButton(
                                    onClick = onSendOriginal,
                                    shape = RoundedCornerShape(11.dp),
                                ) {
                                    Text(stringResource(R.string.deliver_send_original_files))
                                }
                            }
                        }
                    }
                }
                PreviewMode.FOLDER -> FolderRow(folder = state.folder, onPickFolder = onPickFolder)
            }
        }
    }
}

private fun failureTextRes(reason: PlanFailure): Int = when (reason) {
    PlanFailure.NO_TRANSCRIPT -> R.string.deliver_failed_no_transcript
    PlanFailure.NO_FORMAT -> R.string.deliver_failed_no_format
    PlanFailure.IO -> R.string.deliver_failed_io
}

@Composable
private fun ReadyPreview(
    state: DeliverUiState,
    preview: Preview.Ready,
    onSendOriginal: () -> Unit,
) {
    val appColors = LocalAppColors.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (state.alternativeFormats.isEmpty() && state.formatOverride == null) {
            Text(
                text = stringResource(R.string.deliver_preview_format, formatName(preview.format)),
                style = MaterialTheme.typography.labelMedium,
                color = appColors.onSurfaceMuted,
            )
        }
        if (preview.inlineText) MutedText(stringResource(R.string.deliver_preview_inline_text))
        if (preview.inlineFellBackToFile) MutedText(stringResource(R.string.deliver_preview_inline_fallback))

        val groupCount = preview.groups.size
        if (groupCount > 1) MutedText(stringResource(R.string.deliver_preview_groups, groupCount))

        preview.groups.forEachIndexed { index, files ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (groupCount > 1) {
                    GroupHeader(index + 1, groupCount, files.size, sent = index < state.progress.sent)
                }
                if (files.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = appColors.surfaceSub.copy(alpha = 0.65f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            val visibleFiles = files.take(MAX_FILES_SHOWN)
                            visibleFiles.forEachIndexed { fileIdx, file ->
                                FileRow(file)
                                if (fileIdx < visibleFiles.lastIndex) {
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = appColors.subtleDivider,
                                    )
                                }
                            }
                            if (files.size > MAX_FILES_SHOWN) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = appColors.subtleDivider,
                                )
                                Text(
                                    text = stringResource(R.string.deliver_preview_more_files, files.size - MAX_FILES_SHOWN),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = appColors.onSurfaceMuted,
                                    modifier = Modifier.padding(vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (preview.omitted.isNotEmpty()) {
            OmittedBox(
                omitted = preview.omitted,
                showSendOriginal = state.offersOriginal,
                onSendOriginal = onSendOriginal,
            )
        }
    }
}

@Composable
private fun GroupHeader(number: Int, total: Int, count: Int, sent: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.deliver_preview_group_header, number, total, count),
            style = MaterialTheme.typography.labelLarge,
            color = if (sent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        if (sent) {
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.a11y_deliver_group_sent),
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun FileRow(file: DeliveryFile) {
    val appColors = LocalAppColors.current
    val badge = remember(file.name, file.mimeType) { fileTypeBadge(file) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(badge.color.copy(alpha = if (appColors.isDark) 0.22f else 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = badge.label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.2.sp,
                ),
                color = badge.color,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = file.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
        // 预览里的文件可能还不在磁盘上；不在就不显示大小。
        val bytes = file.file.takeIf { it.isFile }?.length()
        if (bytes != null) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = ByteFormat.string(bytes),
                style = MaterialTheme.typography.labelSmall,
                color = appColors.onSurfaceMuted,
            )
        }
    }
}

private data class FileBadge(val label: String, val color: Color)

private fun fileTypeBadge(file: DeliveryFile): FileBadge {
    val ext = file.name.substringAfterLast('.', "").lowercase()
    val mime = file.mimeType.lowercase()
    return when {
        ext == "zip" || mime.contains("zip") -> FileBadge("ZIP", KindFileColor)
        ext == "md" || mime.contains("markdown") -> FileBadge("MD", KindChatColor)
        ext == "txt" || mime.startsWith("text/") -> FileBadge("TXT", KindChatColor)
        mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "heic") ->
            FileBadge("IMG", KindLinkColor)
        ext == "pdf" || mime.contains("pdf") -> FileBadge("PDF", KindNoteColor)
        mime.startsWith("video/") || ext in setOf("mp4", "mov", "mkv", "avi") ->
            FileBadge("VID", ErrorRed)
        ext in setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx") ->
            FileBadge(ext.take(3).uppercase(), KindNoteColor)
        ext.isNotEmpty() && ext.length <= 4 -> FileBadge(ext.uppercase(), KindFileColor)
        else -> FileBadge("FILE", KindLinkColor)
    }
}

/** 「未随附」清单；有改发原始 ZIP 的路时给按钮。 */
@Composable
private fun OmittedBox(
    omitted: List<String>,
    showSendOriginal: Boolean,
    onSendOriginal: () -> Unit,
) {
    val appColors = LocalAppColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = appColors.surfaceSub,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.deliver_preview_omitted_title, omitted.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            omitted.take(MAX_OMITTED_SHOWN).forEach {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
            if (omitted.size > MAX_OMITTED_SHOWN) {
                MutedText(stringResource(R.string.deliver_preview_omitted_more, omitted.size - MAX_OMITTED_SHOWN))
            }
            if (showSendOriginal) {
                TextButton(
                    onClick = onSendOriginal,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Text(stringResource(R.string.deliver_send_original_zip))
                }
            }
        }
    }
}

/** 紧凑分段格式切换；已经开始分组发送后不可再换。 */
@Composable
private fun SegmentedFormatSwitcher(
    state: DeliverUiState,
    onChooseFormat: (DeliveryFormat?) -> Unit,
) {
    val appColors = LocalAppColors.current
    val preview = state.preview
    if (preview !is Preview.Ready && preview != Preview.Planning) return
    val current = state.format ?: return
    val alternatives = state.alternativeFormats
    if (alternatives.isEmpty() && state.formatOverride == null) return
    val enabled = !state.progress.started && !state.busy && preview is Preview.Ready

    val formats = remember(current, alternatives) {
        (listOf(current) + alternatives).distinct()
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.deliver_format_switch),
                style = MaterialTheme.typography.labelSmall,
                color = appColors.onSurfaceMuted,
            )
            if (state.formatOverride != null && enabled) {
                Text(
                    text = stringResource(R.string.deliver_format_reset),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(role = Role.Button) { onChooseFormat(null) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = appColors.surfaceSub,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.55f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                formats.forEach { format ->
                    val selected = format == current
                    val interactionSource = remember { MutableInteractionSource() }
                    val bg by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                        animationSpec = tween(160),
                        label = "segmentBg",
                    )
                    val textColor by animateColorAsState(
                        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(160),
                        label = "segmentText",
                    )
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = bg,
                        shadowElevation = if (selected && !appColors.isDark) 0.8.dp else 0.dp,
                        modifier = Modifier
                            .pressScale(interactionSource, targetScale = 0.96f)
                            .clip(RoundedCornerShape(9.dp))
                            .clickable(
                                enabled = enabled && !selected,
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onChooseFormat(format) },
                            ),
                    ) {
                        Text(
                            text = formatName(format),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = textColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MutedText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

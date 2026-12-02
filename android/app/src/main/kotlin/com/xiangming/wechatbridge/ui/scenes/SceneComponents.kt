package com.xiangming.wechatbridge.ui.scenes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.scene.AgentId
import com.xiangming.wechatbridge.core.scene.WeChatScene
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatGreen

@Composable
internal fun GroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun SubtleCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.75.dp,
        color = LocalAppColors.current.subtleDivider,
    )
}

@Composable
internal fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().padding(horizontal = 6.dp),
    )
}

@Composable
internal fun SectionFooter(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = LocalAppColors.current.onSurfaceMuted,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
    )
}

/** 顶部轻玻璃状态胶囊条：展示「已启用 X / Y 个场景」+ 品牌绿进度小圆点。 */
@Composable
internal fun ScenesStatusBar(
    enabledCount: Int,
    totalCount: Int,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    BridgeGlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = CircleShape,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(
                            if (enabledCount > 0) WeChatGreen.copy(alpha = 0.16f)
                            else appColors.surfaceSub,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (enabledCount > 0) MaterialTheme.colorScheme.primary
                                else appColors.onSurfaceMuted,
                            ),
                    )
                }
                Text(
                    text = "已启用 $enabledCount / $totalCount 个场景",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (totalCount > 0) {
                val dotCount = totalCount.coerceAtMost(8)
                val litDots = if (totalCount <= 8) {
                    enabledCount
                } else {
                    ((enabledCount.toFloat() / totalCount) * dotCount).toInt().coerceIn(
                        if (enabledCount > 0) 1 else 0,
                        dotCount,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(dotCount) { index ->
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index < litDots) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                        )
                    }
                }
            }
        }
    }
}

/** 官方场景按稳定 ID 映射独立图标；未知官方场景与自定义场景均有安全兜底。 */
internal fun sceneIcon(scene: WeChatScene): ImageVector = when {
    !scene.isOfficial -> AppIcons.FillInput
    scene.id.endsWith("customer-review") -> AppIcons.SceneCustomer
    scene.id.endsWith("project-sync") -> AppIcons.SceneProject
    scene.id.endsWith("daily-summary") -> AppIcons.SceneSummary
    scene.id.endsWith("article-extract") -> AppIcons.SceneArticle
    scene.id.endsWith("video-reading") -> AppIcons.SceneVideo
    else -> AppIcons.NavScenes
}

/** 2 列 Bento 场景卡片：启用态柔和绿白顶光 + 绿边框；未启用态素雅纯白。 */
@Composable
internal fun SceneBentoCard(
    scene: WeChatScene,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
) {
    val appColors = LocalAppColors.current
    val enableLabel = stringResource(R.string.a11y_scene_enable, scene.name)
    BridgeBentoCard(
        modifier = modifier.heightIn(min = 156.dp),
        cornerRadius = 20.dp,
        highlighted = scene.enabled,
        contentPadding = PaddingValues(14.dp),
        onClick = onOpen,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 132.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 顶部：左侧圆角图标徽章 + 右上角紧凑品牌绿 Switch
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (scene.enabled) appColors.surfaceTint else appColors.surfaceSub,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = sceneIcon(scene),
                            contentDescription = null,
                            tint = if (scene.enabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Switch(
                        checked = scene.enabled,
                        onCheckedChange = onToggle,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = MaterialTheme.colorScheme.primary,
                            checkedBorderColor = MaterialTheme.colorScheme.primary,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            uncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .scale(0.82f)
                            .semantics { contentDescription = enableLabel },
                    )
                }

                // 中部：加粗场景名（最多 2 行）+ 摘要说明（最多 3 行）
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = scene.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (scene.summary.isNotEmpty()) {
                        Text(
                            text = scene.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 底部推底：官方/自定义小标签 + 已启用/未启用状态 + 自定义场景删除入口
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (scene.enabled) {
                            appColors.surfaceTint
                        } else {
                            appColors.surfaceSub
                        },
                    ) {
                        Text(
                            text = if (scene.isOfficial) "官方" else "自定义",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (scene.enabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (scene.enabled) MaterialTheme.colorScheme.primary
                                    else appColors.onSurfaceMuted.copy(alpha = 0.6f),
                                ),
                        )
                        Text(
                            text = if (scene.enabled) "已启用" else "未启用",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (scene.enabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                appColors.onSurfaceMuted
                            },
                            maxLines = 1,
                        )
                    }
                }
                if (onDelete != null) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.a11y_scene_delete, scene.name),
                            tint = appColors.onSurfaceMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 场景一行：点行进编辑页，开关绑定的是这个场景自己的启用状态。 */
@Composable
internal fun SceneRow(
    scene: WeChatScene,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                scene.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (scene.summary.isNotEmpty()) {
                Text(
                    scene.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onDelete != null) {
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.a11y_scene_delete, scene.name),
                        tint = LocalAppColors.current.onSurfaceMuted,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            val enableLabel = stringResource(R.string.a11y_scene_enable, scene.name)
            Switch(
                checked = scene.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = enableLabel },
            )
        }
    }
}

/** 一个群和它绑定的场景；每个场景可以单独解绑。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupBindingRow(
    group: GroupBinding,
    onUnbind: (sceneId: String) -> Unit,
    onUnbindAll: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                group.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (group.scenes.size > 1) {
                TextButton(onClick = onUnbindAll) { Text(stringResource(R.string.scenes_unbind_all)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (bound in group.scenes) {
                val label = when {
                    bound.name == null -> stringResource(R.string.scenes_bound_missing)
                    !bound.enabled -> stringResource(R.string.scenes_bound_disabled, bound.name)
                    else -> bound.name
                }
                InputChip(
                    selected = false,
                    onClick = { onUnbind(bound.id) },
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.scenes_unbind_scene, bound.name ?: label),
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun agentLabel(agent: AgentId): String = stringResource(
    when (agent) {
        AgentId.CHATGPT_CODEX -> R.string.scenes_agent_chatgpt_codex
        AgentId.CLAUDE -> R.string.scenes_agent_claude
        AgentId.DOUBAO -> R.string.scenes_agent_doubao
        AgentId.QWEN_WORK -> R.string.scenes_agent_qwen_work
        AgentId.WORK_BUDDY -> R.string.scenes_agent_work_buddy
        AgentId.WE_SIGHT -> R.string.scenes_agent_we_sight
    },
)

@Composable
internal fun noticeText(notice: ScenesNotice): String = when (notice) {
    is ScenesNotice.Imported -> stringResource(R.string.scenes_notice_imported, notice.count)
    is ScenesNotice.ImportFailed ->
        stringResource(R.string.scenes_notice_import_failed, notice.reason ?: stringResource(R.string.scenes_error_unknown))
    is ScenesNotice.Exported -> stringResource(R.string.scenes_notice_exported, notice.count)
    is ScenesNotice.ExportFailed ->
        stringResource(R.string.scenes_notice_export_failed, notice.reason ?: stringResource(R.string.scenes_error_unknown))
    ScenesNotice.ExportEmpty -> stringResource(R.string.scenes_notice_export_empty)
    is ScenesNotice.Copied -> stringResource(R.string.scenes_notice_copied, notice.name)
}

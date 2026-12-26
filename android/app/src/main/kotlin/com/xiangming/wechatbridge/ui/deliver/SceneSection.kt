package com.xiangming.wechatbridge.ui.deliver

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.deliver.DeliverUiState
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/** 场景与提示词区块：横向快捷场景胶囊 + 单行当前场景摘要，点击平滑展开/收起 Prompt 编辑框。 */
@Composable
internal fun SceneSection(
    state: DeliverUiState,
    onSelectScene: (String?) -> Unit,
    onEditPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val initialSceneId = remember(state.loading) { state.sceneId }
    val showAutoMatchSource = state.sceneId != null && state.sceneId == initialSceneId
    val nonBindingSourceText = if (showAutoMatchSource && state.sceneSource != SceneMatchSource.BINDING) {
        sceneSourceText(state.sceneSource)
    } else {
        null
    }
    var promptExpanded by rememberSaveable(state.sceneId) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(AppMotion.contentSizeSpring()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 横向快捷场景胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SceneCapsule(
                label = stringResource(R.string.deliver_scene_none),
                selected = state.sceneId == null,
                onClick = { onSelectScene(null) },
            )
            state.scenes.forEach { scene ->
                SceneCapsule(
                    label = scene.name,
                    selected = state.sceneId == scene.id,
                    onClick = { onSelectScene(scene.id) },
                )
            }
        }

        if (nonBindingSourceText != null) {
            Text(
                text = nonBindingSourceText,
                style = MaterialTheme.typography.labelSmall,
                color = appColors.onSurfaceMuted,
            )
        }

        // 单行当前场景摘要 + 可展开 Prompt 编辑框
        if (state.sceneId != null) {
            val chevronRotation by animateFloatAsState(
                targetValue = if (promptExpanded) 90f else 0f,
                animationSpec = AppMotion.snappySpring(),
                label = "promptChevron",
            )
            val summaryText = state.prompt
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: stringResource(R.string.deliver_prompt_empty_hint)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(AppMotion.contentSizeSpring()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = appColors.surfaceSub,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { promptExpanded = !promptExpanded },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = AppIcons.FillInput,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.prompt.isBlank()) {
                                appColors.onSurfaceMuted
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (promptExpanded) R.string.deliver_prompt_collapse else R.string.deliver_prompt_edit,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(2.dp))
                        Icon(
                            imageVector = AppIcons.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier
                                .size(14.dp)
                                .rotate(chevronRotation),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                if (promptExpanded) {
                    OutlinedTextField(
                        value = state.prompt,
                        onValueChange = onEditPrompt,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.deliver_prompt_label)) },
                        textStyle = MaterialTheme.typography.bodySmall,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedContainerColor = MaterialTheme.colorScheme.surface,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        ),
                        minLines = 3,
                        maxLines = 8,
                    )
                    Text(
                        text = stringResource(R.string.deliver_prompt_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = appColors.onSurfaceMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun SceneCapsule(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = if (selected) appColors.surfaceTint else appColors.surfaceSub,
        animationSpec = tween(160),
        label = "sceneCapsuleBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = tween(160),
        label = "sceneCapsuleBorder",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(160),
        label = "sceneCapsuleText",
    )

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .pressScale(interactionSource, targetScale = 0.96f)
            .clip(RoundedCornerShape(999.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun sceneSourceText(source: SceneMatchSource): String? = when (source) {
    SceneMatchSource.BINDING -> stringResource(R.string.deliver_scene_source_binding)
    SceneMatchSource.KEYWORD -> stringResource(R.string.deliver_scene_source_keyword)
    SceneMatchSource.FINGERPRINT -> stringResource(R.string.deliver_scene_source_fingerprint)
    SceneMatchSource.LAST_USED -> stringResource(R.string.deliver_scene_source_last_used)
    SceneMatchSource.DEFAULT_SCENE -> stringResource(R.string.deliver_scene_source_default)
    SceneMatchSource.NONE -> null
}

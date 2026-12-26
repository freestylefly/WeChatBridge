package com.xiangming.wechatbridge.ui.deliver

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.deliver.DeliverUiState
import com.xiangming.wechatbridge.deliver.Preview
import com.xiangming.wechatbridge.deliver.SendBlock
import com.xiangming.wechatbridge.deliver.TargetOption
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/** 投递面板的无状态内容；[DeliverScreen] 接 ViewModel，预览直接喂 [DeliverUiState]。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeliverContent(
    state: DeliverUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onSelectTarget: (TargetOption) -> Unit,
    onUnavailableTarget: (TargetOption) -> Unit,
    onSelectScene: (String?) -> Unit,
    onEditPrompt: (String) -> Unit,
    onChooseFormat: (DeliveryFormat?) -> Unit,
    onSendOriginal: () -> Unit,
    onSend: () -> Unit,
    onPickFolder: () -> Unit = {},
    onChooseGroup: (String) -> Unit = {},
    onCreateGroup: (String) -> Unit = {},
    onBindScene: () -> Unit = {},
) {
    Box(modifier = Modifier.fillMaxSize()) {
        BridgeAmbientBackdrop()

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = if (state.batchCount > 1) {
                                stringResource(R.string.deliver_title_merged, state.batchCount)
                            } else {
                                stringResource(R.string.nav_deliver)
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                )
            },
            bottomBar = {
                if (!state.loading && !state.missingBatches) {
                    SendBar(state = state, onSend = onSend, onDone = onDone)
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = Color.Transparent,
        ) { padding ->
            when {
                state.loading -> CenteredBox(padding) { CircularProgressIndicator() }
                state.missingBatches -> CenteredBox(padding) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.deliver_missing_batches),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
                    }
                }
                else -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // 1. 顶部「待投递内容摘要卡」高亮 Bento 卡
                    SummaryStripCard(state = state)

                    // 2. 目标宫格 Bento 卡
                    SectionCard(title = stringResource(R.string.deliver_section_targets)) {
                        TargetGrid(
                            targets = state.targets,
                            selectedId = state.selectedTargetId,
                            onSelect = onSelectTarget,
                            onUnavailable = onUnavailableTarget,
                        )
                    }

                    // 3. 场景与提示词 + 将投递的内容（选中目标后呈现决策漏斗下半段）
                    if (state.selectedTarget != null) {
                        val autoMatchedByGroup = state.sceneId != null &&
                            state.sceneSource == SceneMatchSource.BINDING
                        SectionCard(
                            title = stringResource(R.string.deliver_section_scene),
                            trailingBadge = if (autoMatchedByGroup) {
                                {
                                    AutoMatchedBadge(stringResource(R.string.deliver_scene_auto_matched))
                                }
                            } else {
                                null
                            },
                        ) {
                            GroupRow(state, onChooseGroup, onCreateGroup, onBindScene)
                            SceneSection(state, onSelectScene, onEditPrompt)
                        }

                        SectionCard(title = stringResource(R.string.deliver_section_preview)) {
                            PreviewSection(
                                state = state,
                                onChooseFormat = onChooseFormat,
                                onSendOriginal = onSendOriginal,
                                onPickFolder = onPickFolder,
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

/** 顶部「待投递内容摘要卡」：高亮绿白 Bento 卡，展示聊天标题/批次数与消息/附件概览胶囊。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryStripCard(state: DeliverUiState) {
    val appColors = LocalAppColors.current
    val isMerged = state.batchCount > 1
    val title = if (isMerged) {
        stringResource(R.string.deliver_title_merged, state.batchCount)
    } else {
        state.chatName?.takeIf { it.isNotBlank() }
            ?: state.group.name?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.deliver_summary_single_default)
    }
    val readyPreview = state.preview as? Preview.Ready
    val subtitle = if (isMerged) {
        val chat = state.chatName?.takeIf { it.isNotBlank() } ?: state.group.name?.takeIf { it.isNotBlank() }
        chat ?: stringResource(R.string.deliver_summary_merged_sub, state.batchCount)
    } else {
        state.group.name?.takeIf { it.isNotBlank() && it != title }
            ?: stringResource(R.string.deliver_summary_single_sub)
    }

    val pills = buildList {
        if (isMerged) {
            add(stringResource(R.string.deliver_summary_batch_badge, state.batchCount) to true)
        }
        if (readyPreview != null) {
            add(formatName(readyPreview.format) to false)
            if (readyPreview.fileCount > 0) {
                add(stringResource(R.string.deliver_summary_files_count, readyPreview.fileCount) to true)
            }
            if (readyPreview.inlineText) {
                add(stringResource(R.string.deliver_summary_inline_tag) to false)
            }
        }
    }

    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        highlighted = true,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(appColors.surfaceTint),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isMerged) AppIcons.NavRelay else AppIcons.ChatBubble,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (pills.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((label, accent) in pills) {
                        Surface(
                            shape = CircleShape,
                            color = if (accent) appColors.surfaceTint else appColors.surfaceSub,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (accent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoMatchedBadge(text: String) {
    val appColors = LocalAppColors.current
    Surface(
        shape = CircleShape,
        color = appColors.surfaceTint,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun CenteredBox(padding: PaddingValues, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 干净的 Bento 分区卡片。 */
@Composable
private fun SectionCard(
    title: String,
    trailingBadge: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                trailingBadge?.invoke()
            }
            content()
        }
    }
}

/** 底部悬浮发射胶囊操作栏：带 navigationBarsPadding 与柔和渐隐底衬。 */
@Composable
private fun SendBar(state: DeliverUiState, onSend: () -> Unit, onDone: () -> Unit) {
    val doneInteraction = remember { MutableInteractionSource() }
    val backdropFade = Brush.verticalGradient(
        colors = listOf(
            Color.Transparent,
            MaterialTheme.colorScheme.background.copy(alpha = 0.88f),
            MaterialTheme.colorScheme.background,
        ),
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(backdropFade),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.sendBlock == SendBlock.NOT_INSTALLED) {
                state.selectedTarget?.let {
                    BridgeGlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        shadowElevation = 4.dp,
                    ) {
                        Text(
                            text = stringResource(R.string.deliver_block_not_installed, it.name),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                BridgePrimaryCapsuleButton(
                    text = sendTitle(state),
                    onClick = onSend,
                    enabled = state.canSend && !state.busy,
                    height = 52.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 22.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                }
            }

            if (state.delivered) {
                OutlinedButton(
                    onClick = onDone,
                    interactionSource = doneInteraction,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .pressScale(doneInteraction),
                ) {
                    Text(
                        text = stringResource(R.string.deliver_done),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun sendTitle(state: DeliverUiState): String {
    val target = state.selectedTarget
    return when {
        state.progress.isContinuation ->
            stringResource(R.string.deliver_send_continue, state.progress.next, state.progress.total)
        state.progress.complete -> stringResource(R.string.deliver_sent_all)
        target != null && target.isWriter -> stringResource(R.string.deliver_save_to, target.name)
        target != null -> stringResource(R.string.deliver_send_to, target.name)
        else -> stringResource(R.string.deliver_send)
    }
}

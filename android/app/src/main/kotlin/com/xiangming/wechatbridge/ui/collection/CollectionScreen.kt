package com.xiangming.wechatbridge.ui.collection

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.notify.CollectNotification
import com.xiangming.wechatbridge.receive.DropDestination
import com.xiangming.wechatbridge.ui.drop.DropResultsEffect
import com.xiangming.wechatbridge.ui.drop.DropTargetBox
import com.xiangming.wechatbridge.ui.relay.RelayCardText
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale
import java.time.Instant
import java.time.ZoneId

/** 收集详情：顶部淡绿提示卡 + 16dp 批次白卡列表 + 吸底双按钮栏（「继续收集」+「合并并投递」）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionScreen(
    collectionId: String,
    onBack: () -> Unit,
    onDeliver: (batchIds: List<String>) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as App
    val container = app.container
    val viewModel: CollectionViewModel = viewModel(key = "collection-$collectionId") {
        CollectionViewModel(
            collectionId = CollectionViewModel.parseId(collectionId),
            store = container.relayStore,
            onChanged = { CollectNotification.sync(app, container.relayStore) },
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle(initialValue = viewModel.initial)
    var seen by rememberSaveable { mutableStateOf(false) }
    var confirmAbandon by rememberSaveable { mutableStateOf(false) }
    val resources = context.resources
    val text = remember(resources) { RelayCardText(resources, Instant.now(), ZoneId.systemDefault()) }
    val appColors = LocalAppColors.current

    // Finished or abandoned elsewhere (the notification, a delivery): leave the page.
    LaunchedEffect(state.collection == null) {
        if (state.collection != null) seen = true else if (seen) onBack()
    }

    val collection = state.collection
    val snackbarHostState = remember { SnackbarHostState() }
    DropResultsEffect(snackbarHostState)
    val dropId = remember(collectionId) { CollectionViewModel.parseId(collectionId) }

    val summaryText = if (collection != null) {
        state.messageCount?.let { stringResource(R.string.collect_summary, state.rows.size, it) }
            ?: stringResource(R.string.collect_summary_unknown, state.rows.size)
    } else {
        null
    }

    DropTargetBox(
        destination = dropId?.let(DropDestination::Collection) ?: DropDestination.Relay,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            BridgeAmbientBackdrop()
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = MaterialTheme.colorScheme.background.copy(alpha = 0.88f),
                        ),
                        title = {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    collection?.name?.ifEmpty { null } ?: stringResource(R.string.collect_title_untitled),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (summaryText != null) {
                                    Text(
                                        summaryText,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = appColors.onSurfaceMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                        },
                        actions = {
                            if (collection != null) {
                                TextButton(onClick = { confirmAbandon = true }) {
                                    Text(
                                        stringResource(R.string.collect_abandon),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                    )
                },
                bottomBar = {
                    if (collection != null) {
                        CollectionBottomBar(
                            canDeliver = state.canDeliver,
                            onContinue = {
                                viewModel.keywordCopied()
                                onBack()
                            },
                            onDeliver = { onDeliver(viewModel.deliveryIds(state)) },
                        )
                    }
                },
            ) { padding ->
                if (collection == null) {
                    Box(
                        Modifier.fillMaxSize().padding(padding).padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.collect_gone),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    return@Scaffold
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "tip-card") {
                        val anchor = state.nextAnchor
                        if (anchor != null) {
                            NextBatchCard(anchor, text, onCopied = viewModel::keywordCopied)
                        } else {
                            CollectionTintCard(summary = summaryText.orEmpty())
                        }
                    }
                    if (state.rows.isEmpty()) {
                        item(key = "empty") {
                            BridgeBentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 20.dp,
                                contentPadding = PaddingValues(16.dp),
                            ) {
                                Text(
                                    stringResource(R.string.collect_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    items(state.rows, key = { it.id }) { row ->
                        BatchRowCard(row, text, resources, onRemove = { viewModel.remove(row.id) })
                    }
                    item(key = "footer-hints") {
                        Column(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                stringResource(R.string.collect_merge_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = appColors.onSurfaceMuted,
                            )
                            Text(
                                stringResource(R.string.collect_removed_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = appColors.onSurfaceMuted,
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmAbandon) {
        AlertDialog(
            onDismissRequest = { confirmAbandon = false },
            title = { Text(stringResource(R.string.collect_abandon_title)) },
            text = { Text(stringResource(R.string.collect_abandon_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAbandon = false
                    viewModel.abandon()
                    onBack()
                }) { Text(stringResource(R.string.collect_abandon_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAbandon = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun CollectionBottomBar(
    canDeliver: Boolean,
    onContinue: () -> Unit,
    onDeliver: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val continueInteraction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BridgeGlassSurface(
            modifier = Modifier
                .weight(1f)
                .height(50.dp)
                .pressScale(continueInteraction, targetScale = 0.97f),
            shape = CircleShape,
            shadowElevation = 10.dp,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = continueInteraction,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = onContinue,
                    )
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.collect_continue),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BridgePrimaryCapsuleButton(
            text = stringResource(R.string.collect_merge_deliver),
            onClick = onDeliver,
            icon = Icons.AutoMirrored.Filled.Send,
            enabled = canDeliver,
            height = 50.dp,
            modifier = Modifier.weight(1.4f),
        )
    }
}

@Composable
private fun CollectionTintCard(summary: String) {
    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        highlighted = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.collect_tip_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            if (summary.isNotEmpty()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
            }
            Text(
                stringResource(R.string.collect_merge_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
            )
        }
    }
}

@Composable
private fun BatchRowCard(
    row: CollectionBatchRow,
    text: RelayCardText,
    resources: Resources,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val summary = row.summary
    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(
                modifier = Modifier.weight(1f).padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(appColors.surfaceTint)
                            .border(0.6.dp, appColors.surfaceTintBorder, CircleShape)
                            .padding(horizontal = 9.dp, vertical = 2.5.dp),
                    ) {
                        Text(
                            resources.getString(R.string.collect_batch_label, row.number),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                        )
                    }
                    val meta = buildList {
                        if (summary != null) {
                            val count = summary.messageCount
                            add(
                                if (count != null) resources.getString(R.string.collect_batch_count, count)
                                else resources.getString(R.string.collect_batch_count_unknown),
                            )
                        }
                        row.entry?.let { add(text.time(it)) }
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            meta,
                            style = MaterialTheme.typography.labelMedium,
                            color = appColors.onSurfaceMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                when {
                    row.entry == null || summary == null ->
                        Text(
                            stringResource(R.string.collect_batch_reading),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    summary.kind != RelaySummary.Kind.CHAT || (summary.preview.isEmpty() && summary.last == null) ->
                        Text(
                            stringResource(R.string.collect_batch_unreadable),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    else -> {
                        summary.preview.firstOrNull()?.let { first ->
                            Text(
                                stringResource(R.string.collect_batch_first, first),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        summary.last?.let { last ->
                            Text(
                                stringResource(R.string.collect_batch_last, last.sender, last.text),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.collect_remove),
                    tint = appColors.onSurfaceMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/** 绿白定位书签卡：左侧品牌绿竖条 + 浅绿底定位内容 + 一键复制胶囊按钮。 */
@Composable
private fun NextBatchCard(anchor: NextBatchAnchor, text: RelayCardText, onCopied: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    var copied by rememberSaveable(anchor.keyword) { mutableStateOf(false) }
    val copyInteraction = remember { MutableInteractionSource() }

    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        highlighted = true,
        contentPadding = PaddingValues(0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .background(appColors.surfaceTint.copy(alpha = if (appColors.isDark) 0.55f else 0.72f)),
        ) {
            // 左侧醒目品牌绿竖条书签锚点
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(colors.primary),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = stringResource(R.string.collect_next_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onPrimaryContainer,
                    )
                    Text(
                        text = stringResource(R.string.collect_next_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onPrimaryContainer.copy(alpha = 0.82f),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surface.copy(alpha = if (appColors.isDark) 0.65f else 0.88f))
                        .border(0.75.dp, appColors.surfaceTintBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.collect_next_last, anchor.sender, text.range(anchor.date, null)),
                        style = MaterialTheme.typography.labelSmall,
                        color = appColors.onSurfaceMuted,
                    )
                    Text(
                        text = anchor.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = colors.onSurface,
                    )
                }

                Row(
                    modifier = Modifier
                        .pressScale(copyInteraction, targetScale = 0.96f)
                        .clip(CircleShape)
                        .background(if (copied) colors.primary else colors.surface)
                        .border(
                            width = 0.9.dp,
                            color = if (copied) colors.primary else appColors.surfaceTintBorder,
                            shape = CircleShape,
                        )
                        .clickable(
                            interactionSource = copyInteraction,
                            indication = LocalIndication.current,
                            role = Role.Button,
                            onClick = {
                                val clipboard = context.getSystemService<ClipboardManager>()
                                val ok = runCatching {
                                    clipboard?.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, anchor.keyword))
                                }.isSuccess && clipboard != null
                                if (ok) {
                                    copied = true
                                    onCopied()
                                }
                            },
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Filled.Check else Icons.Filled.Search,
                        contentDescription = null,
                        tint = if (copied) Color.White else colors.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (copied) {
                            stringResource(R.string.collect_copied_keyword, anchor.keyword)
                        } else {
                            stringResource(R.string.collect_copy_keyword)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (copied) Color.White else colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private const val CLIP_LABEL = "WeChatBridge keyword"

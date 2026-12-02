package com.xiangming.wechatbridge.receive

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.util.ByteFormat
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import com.xiangming.wechatbridge.ui.theme.WeChatGreen
import com.xiangming.wechatbridge.ui.theme.pressScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Receipt card (A1.11), the Compose counterpart of iOS `ReceiptView`.
 *
 * - [ReceiptUiState.Importing]: progress only, not dismissible.
 * - [ReceiptUiState.Saved]: summary + buttons; closes itself via [onDone] after
 *   [AUTO_DISMISS_MILLIS] with a smooth 3dp top countdown bar that pauses while the
 *   user's finger touches the card, or sooner on scrim tap / 完成.
 * - [ReceiptUiState.NotSaved]: the reason stays until the user taps 「好」 (no timer, like iOS).
 *
 * 「投给上次目标」 shows only when [ReceiptUiState.Saved.lastTargetId] is set; 「加入收集」 only
 * while the batch is in no collection ([ReceiptUiState.Saved.collectedBatchNumber] is null).
 */
@Composable
fun ReceiptSheet(
    state: ReceiptUiState,
    onDone: () -> Unit,
    onDeliverToLastTarget: () -> Unit = {},
    onAddToCollection: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val ext = LocalAppColors.current
    val density = LocalDensity.current

    val isRobolectric = remember {
        Build.FINGERPRINT.equals("robolectric", ignoreCase = true) ||
            Build.PRODUCT.equals("robolectric", ignoreCase = true)
    }
    var visible by remember { mutableStateOf(isRobolectric) }
    var dismissing by remember { mutableStateOf(false) }
    if (!isRobolectric) {
        LaunchedEffect(Unit) { visible = true }
    }

    val dismissWithMotion: () -> Unit = {
        if (!dismissing) {
            dismissing = true
            visible = false
            scope.launch {
                delay(EXIT_ANIM_MILLIS)
                onDone()
            }
        }
    }

    // 顶部倒计时进度（仅 Saved 状态运行，手指触碰卡片时立即暂停，松手继续）
    var isPaused by remember(state) { mutableStateOf(false) }
    val countdownProgress = remember(state) { Animatable(1f) }
    if (state is ReceiptUiState.Saved) {
        LaunchedEffect(state, isPaused) {
            if (!isPaused && !dismissing) {
                val remainingMillis = (AUTO_DISMISS_MILLIS * countdownProgress.value).roundToInt().coerceAtLeast(0)
                if (remainingMillis > 0) {
                    countdownProgress.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = remainingMillis, easing = LinearEasing),
                    )
                }
                if (!isPaused && countdownProgress.value <= 0.001f) {
                    dismissWithMotion()
                }
            }
        }
    }

    val slideDistancePx = with(density) { 56.dp.toPx() }
    val translationY by animateFloatAsState(
        targetValue = if (visible) 0f else slideDistancePx,
        animationSpec = if (visible) AppMotion.playfulSpring() else tween(durationMillis = EXIT_ANIM_MILLIS.toInt()),
        label = "receiptSlideY",
    )
    val cardAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) 180 else EXIT_ANIM_MILLIS.toInt()),
        label = "receiptCardAlpha",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = if (visible) 0.18f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "receiptScrimAlpha",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scrim.copy(alpha = scrimAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = state is ReceiptUiState.Saved,
                onClickLabel = stringResource(R.string.a11y_receipt_dismiss),
                onClick = dismissWithMotion,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        BridgeGlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(14.dp)
                .graphicsLayer {
                    this.translationY = translationY
                    alpha = cardAlpha
                }
                // 手指触碰卡片任意区域时暂停倒计时（不拦截子按钮点击事件）。
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            isPaused = event.changes.any { it.pressed }
                        }
                    }
                }
                // Swallow taps on the card itself so only the scrim (and buttons) dismiss.
                // A gesture detector (not clickable) so TalkBack doesn't announce the card as a button.
                .pointerInput(Unit) { detectTapGestures {} },
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 14.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                if (state is ReceiptUiState.Saved) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(ext.surfaceSub),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(countdownProgress.value.coerceIn(0f, 1f))
                                .background(colors.primary),
                        )
                    }
                }
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (state) {
                        is ReceiptUiState.Importing -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                ReceiptStatusBadge(
                                    icon = AppIcons.NavRelay,
                                    accent = WeChatGreen,
                                )
                                Text(
                                    text = stringResource(R.string.receive_importing),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                )
                            }
                            if (isRobolectric) {
                                LinearProgressIndicator(
                                    progress = { 0.35f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    color = colors.primary,
                                    trackColor = ext.surfaceSub,
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    color = colors.primary,
                                    trackColor = ext.surfaceSub,
                                )
                            }
                        }
                        is ReceiptUiState.Saved -> SavedBody(
                            state = state,
                            onDone = dismissWithMotion,
                            onDeliverToLastTarget = onDeliverToLastTarget,
                            onAddToCollection = onAddToCollection,
                        )
                        is ReceiptUiState.NotSaved -> NotSavedBody(state, dismissWithMotion)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiptStatusBadge(
    icon: ImageVector,
    accent: Color,
) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.24f), accent.copy(alpha = 0.06f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedBody(
    state: ReceiptUiState.Saved,
    onDone: () -> Unit,
    onDeliverToLastTarget: () -> Unit,
    onAddToCollection: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = LocalAppColors.current
    val title = when {
        state.collectedBatchNumber != null ->
            stringResource(R.string.receive_collected_batch, state.collectedBatchNumber)
        state.collect -> stringResource(R.string.receive_collected)
        else -> stringResource(R.string.receive_saved)
    }
    val countsSeparator = stringResource(R.string.receive_counts_separator)
    val counts = buildList {
        state.messageCount?.let { add(pluralStringResource(R.plurals.receive_messages, it, it)) }
        state.attachmentCount?.let { add(pluralStringResource(R.plurals.receive_attachments, it, it)) }
        if (isEmpty()) add(pluralStringResource(R.plurals.receive_files, state.itemCount, state.itemCount))
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReceiptStatusBadge(
            icon = Icons.Filled.Check,
            accent = WeChatGreen,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                text = counts.joinToString(countsSeparator) + countsSeparator + ByteFormat.string(state.byteCount),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
        }
    }
    if (!state.isWeChatFormat) {
        Text(
            text = state.itemNames.joinToString(stringResource(R.string.receive_names_separator)),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    for (preview in listOfNotNull(state.first, state.last)) {
        Text(
            text = stringResource(R.string.receive_message_line, preview.sender, preview.text),
            style = MaterialTheme.typography.bodySmall,
            color = ext.onSurfaceMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (state.hasNonWeChatArchive) {
        Text(
            text = stringResource(R.string.receive_not_wechat),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
    if (state.collect || state.collectedBatchNumber != null) {
        Text(
            text = stringResource(R.string.receive_collect_next_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.primary,
        )
    }
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!state.collect && state.collectedBatchNumber == null) {
            ReceiptSecondaryButton(
                label = stringResource(R.string.receive_action_collect),
                onClick = onAddToCollection,
            )
        }
        ReceiptSecondaryButton(
            label = stringResource(R.string.receive_action_done),
            onClick = onDone,
        )
        if (state.lastTargetId != null) {
            ReceiptPrimaryButton(
                label = stringResource(R.string.receive_action_deliver_last),
                onClick = onDeliverToLastTarget,
            )
        }
    }
}

@Composable
private fun ReceiptPrimaryButton(label: String, onClick: () -> Unit) {
    BridgePrimaryCapsuleButton(
        text = label,
        onClick = onClick,
        height = 42.dp,
    )
}

@Composable
private fun ReceiptSecondaryButton(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = LocalAppColors.current.surfaceSub,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp, 0.dp, 0.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        interactionSource = interaction,
        modifier = Modifier
            .height(42.dp)
            .pressScale(interaction),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun NotSavedBody(state: ReceiptUiState.NotSaved, onDone: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReceiptStatusBadge(
            icon = Icons.Filled.Info,
            accent = MaterialTheme.colorScheme.error,
        )
        Text(
            text = stringResource(R.string.receive_not_saved),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Text(
        text = failureText(state.failure),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    Text(
        text = stringResource(R.string.receive_not_saved_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        ReceiptPrimaryButton(
            label = stringResource(R.string.receive_action_ok),
            onClick = onDone,
        )
    }
}

@Composable
private fun failureText(failure: ReceiveFailure): String = when (failure) {
    ReceiveFailure.EmptyShare -> stringResource(R.string.receive_failure_empty_share)
    is ReceiveFailure.TooManyItems -> stringResource(R.string.receive_failure_too_many, UriImporter.MAX_ITEMS, failure.count)
    is ReceiveFailure.EmptyFile -> stringResource(R.string.receive_failure_empty_file, failure.displayName)
    ReceiveFailure.Unreadable -> stringResource(R.string.receive_failure_unreadable)
    ReceiveFailure.StorageFailed -> stringResource(R.string.receive_failure_storage)
}

const val AUTO_DISMISS_MILLIS = 2_000L
private const val EXIT_ANIM_MILLIS = 160L

// ---- Previews (四种状态：单批聊天记录、多文件、收集中、失败) ----

private val previewFirst = MessagePreview("小明", "今天下午三点开会，别迟到", Instant.parse("2026-11-20T06:00:00Z"))
private val previewLast = MessagePreview("小红", "收到，我准时到", Instant.parse("2026-11-20T06:12:00Z"))

private fun previewSaved(
    names: List<String>,
    collect: Boolean = false,
    weChat: Boolean = true,
    collectedBatchNumber: Int? = null,
) = ReceiptUiState.Saved(
    batchId = UUID(0, 1),
    collect = collect,
    itemNames = names,
    byteCount = 482_000,
    messageCount = if (weChat) 128 else null,
    attachmentCount = if (weChat) 6 else null,
    isWeChatFormat = weChat,
    hasNonWeChatArchive = false,
    first = if (weChat) previewFirst else null,
    last = if (weChat) previewLast else null,
    collectedBatchNumber = collectedBatchNumber,
    lastTargetId = "chatgpt",
)

@Preview(name = "单批聊天记录", showBackground = true, heightDp = 420)
@Composable
private fun ReceiptSheetSingleBatchPreview() {
    WeChatBridgeTheme {
        ReceiptSheet(state = previewSaved(listOf("微信聊天记录.zip")), onDone = {})
    }
}

@Preview(name = "多文件", showBackground = true, heightDp = 420)
@Composable
private fun ReceiptSheetMultiFilePreview() {
    WeChatBridgeTheme {
        ReceiptSheet(
            state = previewSaved(listOf("会议纪要.pdf", "报价单.xlsx", "现场照片.jpg"), weChat = false),
            onDone = {},
        )
    }
}

@Preview(name = "收集中", showBackground = true, heightDp = 420)
@Composable
private fun ReceiptSheetCollectingPreview() {
    WeChatBridgeTheme {
        ReceiptSheet(
            state = previewSaved(listOf("微信聊天记录.zip"), collect = true, collectedBatchNumber = 3),
            onDone = {},
        )
    }
}

@Preview(name = "失败", showBackground = true, heightDp = 420)
@Composable
private fun ReceiptSheetFailedPreview() {
    WeChatBridgeTheme {
        ReceiptSheet(
            state = ReceiptUiState.NotSaved(ReceiveFailure.EmptyFile("微信聊天记录.zip"), collect = false),
            onDone = {},
        )
    }
}

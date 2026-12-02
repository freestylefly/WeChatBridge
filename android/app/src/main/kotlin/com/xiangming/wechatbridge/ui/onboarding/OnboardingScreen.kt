package com.xiangming.wechatbridge.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.bubble.BubbleToggle
import com.xiangming.wechatbridge.bubble.OverlayPermission
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/**
 * 首次引导：3 步轻盈白卡图文示意引导
 * 第 1 步：微信转发示意
 * 第 2 步：安卓特色悬浮球引导（可一键开启或跳过）
 * 第 3 步：通知权限与 Obsidian 库（均为可选）
 */
@Composable
fun OnboardingScreen(
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val viewModel = viewModel { OnboardingViewModel(container.preferences, TreeStoreVault(container.treeStore)) }
    val state by viewModel.state.collectAsStateWithLifecycle()

    // 悬浮球状态与权限往返
    val bubbleSettings = container.bubbleSettings
    val bubblePrefEnabled by bubbleSettings.enabled.collectAsStateWithLifecycle()
    var bubbleAwaiting by rememberSaveable { mutableStateOf(false) }
    var bubbleDenied by rememberSaveable { mutableStateOf(false) }
    var overlayTick by remember { mutableIntStateOf(0) }
    val canDrawOverlay = remember(overlayTick) { OverlayPermission.canDraw(context) }

    fun applyBubble(action: BubbleToggle.Action?, launch: () -> Unit) {
        when (action) {
            BubbleToggle.Action.ENABLE -> {
                bubbleAwaiting = false
                bubbleDenied = false
                bubbleSettings.setEnabled(true)
                BubbleService.sync(context)
            }
            BubbleToggle.Action.DISABLE -> {
                bubbleAwaiting = false
                bubbleDenied = false
                bubbleSettings.setEnabled(false)
                BubbleService.sync(context)
            }
            BubbleToggle.Action.REQUEST_PERMISSION -> {
                bubbleAwaiting = true
                launch()
            }
            null -> Unit
        }
    }

    val overlayLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        overlayTick++
        val now = OverlayPermission.canDraw(context)
        val action = BubbleToggle.onReturn(bubbleAwaiting, now)
        if (action == null && bubbleAwaiting) {
            bubbleAwaiting = false
            bubbleDenied = true
        }
        applyBubble(action) {}
    }

    LifecycleResumeEffect(Unit) {
        overlayTick++
        applyBubble(BubbleToggle.onReturn(bubbleAwaiting, OverlayPermission.canDraw(context))) {}
        onPauseOrDispose {}
    }

    var notificationsOn by remember { mutableStateOf(notificationsEnabled(context)) }
    var notificationsDenied by remember { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsOn = granted
        notificationsDenied = !granted
    }
    val vaultLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        viewModel.onVaultPicked(uri)
    }

    val pager = rememberPagerState(initialPage = state.step) { OnboardingViewModel.STEP_COUNT }
    LaunchedEffect(state.step) {
        if (pager.currentPage != state.step) pager.animateScrollToPage(state.step)
    }
    BackHandler(enabled = !state.isFirst) { viewModel.back() }

    OnboardingContent(
        state = state,
        pager = { modifier ->
            // 只靠底部按钮翻页，避免滑动和按钮同时改步骤。
            HorizontalPager(state = pager, modifier = modifier, userScrollEnabled = false) { page ->
                when (page) {
                    0 -> FindStep()
                    1 -> BubbleStep(
                        enabled = bubblePrefEnabled && canDrawOverlay,
                        denied = bubbleDenied,
                        onEnable = {
                            applyBubble(BubbleToggle.onSwitch(true, OverlayPermission.canDraw(context))) {
                                runCatching { overlayLauncher.launch(OverlayPermission.settingsIntent(context)) }
                            }
                        },
                    )
                    else -> SetupStep(
                        notificationsOn = notificationsOn,
                        notificationsDenied = notificationsDenied,
                        onEnableNotifications = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        vaultName = state.vaultName,
                        vaultFailed = state.vaultFailed,
                        onPickVault = { runCatching { vaultLauncher.launch(null) } },
                    )
                }
            }
        },
        onSkip = { viewModel.skip(onFinish) },
        onBack = viewModel::back,
        onNext = { if (state.isLast) viewModel.finish(onFinish) else viewModel.next() },
    )
}

private fun notificationsEnabled(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun OnboardingContent(
    state: OnboardingUiState,
    pager: @Composable (Modifier) -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    val backInteraction = remember { MutableInteractionSource() }

    Box(modifier = Modifier.fillMaxSize()) {
        BridgeAmbientBackdrop()
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onSkip) {
                    Text(
                        stringResource(R.string.onboarding_skip),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) { pager(Modifier.fillMaxSize()) }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val progress = stringResource(R.string.onboarding_progress, state.step + 1, OnboardingViewModel.STEP_COUNT)
                CapsuleProgressDots(
                    step = state.step,
                    modifier = Modifier.semantics { contentDescription = progress },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!state.isFirst) {
                        BridgeGlassSurface(
                            shape = CircleShape,
                            shadowElevation = 8.dp,
                            modifier = Modifier
                                .height(50.dp)
                                .pressScale(backInteraction, targetScale = 0.97f)
                                .clickable(
                                    interactionSource = backInteraction,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = onBack,
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .height(50.dp)
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.onboarding_previous),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                    BridgePrimaryCapsuleButton(
                        text = stringResource(if (state.isLast) R.string.onboarding_start else R.string.onboarding_next),
                        onClick = onNext,
                        height = 50.dp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun CapsuleProgressDots(step: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(OnboardingViewModel.STEP_COUNT) { index ->
            val selected = index == step
            val width by animateDpAsState(
                targetValue = if (selected) 24.dp else 7.dp,
                animationSpec = AppMotion.snappySpring(),
                label = "onboardingDotWidth",
            )
            val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
            Box(
                modifier = Modifier
                    .width(width)
                    .height(7.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun StepPage(
    icon: ImageVector,
    title: String,
    intro: String,
    content: @Composable () -> Unit,
) {
    val appColors = LocalAppColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(appColors.surfaceTint),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

/** 第 1 步：微信转发示意（轻盈白卡 + 清晰编号流程）。 */
@Composable
private fun FindStep() {
    StepPage(
        icon = Icons.Filled.Share,
        title = stringResource(R.string.onboarding_find_title),
        intro = stringResource(R.string.onboarding_find_intro),
    ) {
        CaseCard(
            title = stringResource(R.string.onboarding_case_a_title),
            steps = listOf(
                stringResource(R.string.onboarding_case_a_step1) to Icons.AutoMirrored.Filled.List,
                stringResource(R.string.onboarding_case_a_step2) to Icons.AutoMirrored.Filled.Send,
                stringResource(R.string.onboarding_case_a_step3) to Icons.Filled.MoreVert,
                stringResource(R.string.onboarding_case_a_step4) to Icons.Filled.Check,
            ),
        )
        CaseCard(
            title = stringResource(R.string.onboarding_case_b_title),
            steps = listOf(
                stringResource(R.string.onboarding_case_b_step1) to Icons.Filled.Star,
                stringResource(R.string.onboarding_case_b_step2) to Icons.Filled.Share,
                stringResource(R.string.onboarding_case_b_step3) to Icons.Filled.Check,
            ),
        )
    }
}

/** 第 2 步：安卓特色悬浮球引导（可一键开启，也可跳过）。 */
@Composable
private fun BubbleStep(
    enabled: Boolean,
    denied: Boolean,
    onEnable: () -> Unit,
) {
    val appColors = LocalAppColors.current

    StepPage(
        icon = AppIcons.NavRelay,
        title = stringResource(R.string.onboarding_bubble_title),
        intro = stringResource(R.string.onboarding_bubble_intro),
    ) {
        // 悬浮球轻盈示意白卡
        BridgeBentoCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            highlighted = enabled,
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 示意横幅：左侧模拟微信卡片 + 右侧悬浮绿球
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = appColors.surfaceTint,
                    border = BorderStroke(1.dp, appColors.surfaceTintBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                stringResource(R.string.onboarding_bubble_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                stringResource(R.string.bubble_settings_title),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.inverseSurface,
                                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                    Text(
                                        "+1 · 3",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .width(5.dp)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                        }
                    }
                }

                Reason(Icons.AutoMirrored.Filled.Send, stringResource(R.string.onboarding_bubble_point_1))
                Reason(AppIcons.FillInput, stringResource(R.string.onboarding_bubble_point_2))

                if (enabled) {
                    StatusLine(stringResource(R.string.onboarding_bubble_enabled))
                } else {
                    BridgePrimaryCapsuleButton(
                        text = stringResource(R.string.onboarding_bubble_enable),
                        onClick = onEnable,
                        height = 46.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (denied) {
                        Text(
                            stringResource(R.string.onboarding_bubble_denied),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** 第 3 步：通知权限与 Obsidian 库（双轻盈白卡，均为可选）。 */
@Composable
private fun SetupStep(
    notificationsOn: Boolean,
    notificationsDenied: Boolean,
    onEnableNotifications: () -> Unit,
    vaultName: String?,
    vaultFailed: Boolean,
    onPickVault: () -> Unit,
) {
    val appColors = LocalAppColors.current

    StepPage(
        icon = Icons.Filled.Notifications,
        title = stringResource(R.string.onboarding_setup_title),
        intro = stringResource(R.string.onboarding_setup_intro),
    ) {
        // 卡片 1：通知权限
        BridgeBentoCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            highlighted = notificationsOn,
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(appColors.surfaceTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Notifications,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(stringResource(R.string.onboarding_notify_title), style = MaterialTheme.typography.titleMedium)
                }
                Reason(Icons.AutoMirrored.Filled.List, stringResource(R.string.onboarding_notify_reason_collect))
                Reason(Icons.AutoMirrored.Filled.Send, stringResource(R.string.onboarding_notify_reason_quick))
                if (notificationsOn) {
                    StatusLine(stringResource(R.string.onboarding_notify_enabled))
                } else {
                    OutlinedButton(
                        onClick = onEnableNotifications,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text(stringResource(R.string.onboarding_notify_enable))
                    }
                    if (notificationsDenied) {
                        Text(
                            stringResource(R.string.onboarding_notify_denied),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 卡片 2：Obsidian 库或本地文件夹
        BridgeBentoCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            highlighted = vaultName != null,
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(appColors.surfaceTint),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Create,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(stringResource(R.string.onboarding_vault_title), style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    stringResource(R.string.onboarding_vault_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (vaultName == null) {
                    OutlinedButton(
                        onClick = onPickVault,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text(stringResource(R.string.onboarding_vault_pick))
                    }
                } else {
                    StatusLine(
                        if (vaultName.isEmpty()) {
                            stringResource(R.string.onboarding_vault_chosen_unnamed)
                        } else {
                            stringResource(R.string.onboarding_vault_chosen, vaultName)
                        },
                    )
                    OutlinedButton(
                        onClick = onPickVault,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text(stringResource(R.string.onboarding_vault_change))
                    }
                }
                if (vaultFailed) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.onboarding_vault_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

/** 一条带编号的步骤：编号圆点 + 文案 + 示意图标。 */
@Composable
private fun NumberedStep(number: Int, text: String, icon: ImageVector) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(appColors.surfaceTint),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                number.toString(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(
            icon,
            contentDescription = null,
            tint = appColors.onSurfaceMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun CaseCard(title: String, steps: List<Pair<String, ImageVector>>) {
    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            steps.forEachIndexed { index, (text, icon) -> NumberedStep(index + 1, text, icon) }
        }
    }
}

@Composable
private fun Reason(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 2.dp).size(18.dp),
        )
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun StatusLine(text: String) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(appColors.surfaceTint)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

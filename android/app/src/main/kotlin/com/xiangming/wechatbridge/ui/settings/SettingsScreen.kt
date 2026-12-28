package com.xiangming.wechatbridge.ui.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.update.UpdateChannel
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.update.AppUpdateManager
import com.xiangming.wechatbridge.update.InstallLaunchResult
import com.xiangming.wechatbridge.update.UpdateErrorKind
import com.xiangming.wechatbridge.update.UpdateState
import kotlinx.coroutines.launch
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatGreen

/** 保留天数的可选项；0 是「从不清理」。 */
internal val RetentionOptions = listOf(1, 3, 7, 30, 0)

/**
 * 设置页（UI 2.0 Bento 可视化连接面板）：
 * - 顶部品牌头卡（图标 + 名称 + 版本胶囊 + 本地隐私徽章）
 * - 2 列知识库连接 Bento 卡片（Obsidian 库 & 默认文件夹）+ 子目录配置
 * - 投递目标卡片 / 核心能力卡片 / 收集与中转站卡片 / 支持与关于卡片
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenScenes: () -> Unit,
    onOpenOnboarding: () -> Unit,
    onOpenTargets: () -> Unit,
    showBack: Boolean = false,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val viewModel = viewModel {
        SettingsViewModel(
            preferences = container.preferences,
            treeStore = container.treeStore,
            entries = PackageEntryComponents(container.appContext),
            diagnosticsDirectory = container.inbox.diagnostics,
            appInfo = AppInfo.read(container.appContext),
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val appColors = LocalAppColors.current
    val appInfo = remember(context) { AppInfo.read(context) }

    // 通知状态随前台变化（用户可能刚从系统设置回来）。
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        resumeTick++
        onPauseOrDispose {}
    }

    val message = state.message?.let { messageText(it) }
    LaunchedEffect(state.message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            viewModel.consumeMessage()
        }
    }

    val pickVault = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        viewModel.pickTree(TargetKind.VAULT, it)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        viewModel.pickTree(TargetKind.FOLDER, it)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            viewModel.exportDiagnostics { context.contentResolver.openOutputStream(uri, "wt") }
        }
    }
    val exportName = stringResource(R.string.settings_diagnostics_file_name)

    Box(modifier = Modifier.fillMaxSize()) {
        BridgeAmbientBackdrop()
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = {
                        Text(
                            stringResource(R.string.nav_settings),
                            style = if (showBack) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                        )
                    },
                    navigationIcon = {
                        if (showBack) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.action_back),
                                )
                            }
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                // 顶部品牌头卡
                BrandHeaderCard(appInfo = appInfo)

                // 2 列知识库连接 Bento 卡片 + 子目录配置
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(title = stringResource(R.string.settings_group_delivery_storage))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StorageBentoTile(
                            modifier = Modifier.weight(1f),
                            title = stringResource(R.string.settings_vault_title),
                            folder = state.vault,
                            chooseDescription = stringResource(R.string.settings_vault_choose_desc),
                            rechooseDescription = stringResource(R.string.settings_vault_rechoose_desc),
                            clearDescription = stringResource(R.string.settings_vault_clear_desc),
                            onPick = { pickVault.launch(null) },
                            onClear = { viewModel.clearTree(TargetKind.VAULT) },
                        )
                        StorageBentoTile(
                            modifier = Modifier.weight(1f),
                            title = stringResource(R.string.settings_folder_title),
                            folder = state.folder,
                            chooseDescription = stringResource(R.string.settings_folder_choose_desc),
                            rechooseDescription = stringResource(R.string.settings_folder_rechoose_desc),
                            clearDescription = stringResource(R.string.settings_folder_clear_desc),
                            onPick = { pickFolder.launch(null) },
                            onClear = { viewModel.clearTree(TargetKind.FOLDER) },
                        )
                    }
                    // 2 列紧凑子文件夹输入栏（与上方两张 Bento 卡对齐）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CompactSubfolderPill(
                            modifier = Modifier.weight(1f),
                            value = state.vault.subfolder,
                            defaultSubfolder = viewModel.defaultSubfolder,
                            label = stringResource(R.string.settings_vault_subfolder_label),
                            onValueChange = { viewModel.setSubfolder(TargetKind.VAULT, it) },
                        )
                        CompactSubfolderPill(
                            modifier = Modifier.weight(1f),
                            value = state.folder.subfolder,
                            defaultSubfolder = viewModel.defaultSubfolder,
                            label = stringResource(R.string.settings_folder_subfolder_label),
                            onValueChange = { viewModel.setSubfolder(TargetKind.FOLDER, it) },
                        )
                    }
                    Text(
                        stringResource(R.string.settings_storage_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = appColors.onSurfaceMuted,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    // 投递目标入口卡（放在同一存储与投递分组内，避免重复分组标题）
                    BridgeBentoCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 20.dp,
                        contentPadding = PaddingValues(0.dp),
                    ) {
                        NavRow(
                            title = stringResource(R.string.nav_targets),
                            summary = stringResource(R.string.settings_targets_summary),
                            trailingText = "调整",
                            trailingHighlight = true,
                            onClick = onOpenTargets,
                        )
                        if (showBack) {
                            SubtleSettingsDivider()
                            NavRow(
                                title = stringResource(R.string.nav_scenes),
                                summary = stringResource(R.string.settings_scenes_summary),
                                onClick = onOpenScenes,
                            )
                        }
                    }
                }

                // 核心能力（悬浮球 + 一键填入无障碍）
                SettingsSection(title = stringResource(R.string.settings_group_core)) {
                    BubbleSettingsBlock()
                }

                // 收集与中转站（系统分享入口开关 + 自动清理周期 + 通知权限）
                SettingsSection(title = stringResource(R.string.settings_group_collect_relay)) {
                    EntrySwitch(
                        title = stringResource(R.string.settings_entry_save_title),
                        summary = stringResource(R.string.settings_entry_save_summary),
                        checked = state.saveEntryEnabled,
                        locked = state.isLastEntry(ShareEntry.SAVE),
                        onChange = { viewModel.setEntryEnabled(ShareEntry.SAVE, it) },
                    )
                    SubtleSettingsDivider()
                    EntrySwitch(
                        title = stringResource(R.string.settings_entry_collect_title),
                        summary = stringResource(R.string.settings_entry_collect_summary),
                        checked = state.collectEntryEnabled,
                        locked = state.isLastEntry(ShareEntry.COLLECT),
                        onChange = { viewModel.setEntryEnabled(ShareEntry.COLLECT, it) },
                    )
                    if (state.isLastEntry(ShareEntry.SAVE) || state.isLastEntry(ShareEntry.COLLECT)) {
                        Text(
                            stringResource(R.string.settings_entries_last_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = appColors.onSurfaceMuted,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                        )
                    }
                    SubtleSettingsDivider()
                    RetentionRow(days = state.retentionDays, onSelect = viewModel::setRetentionDays)
                    SubtleSettingsDivider()
                    NotificationRow(resumeTick = resumeTick)
                }

                // 支持与关于（重新查看新手引导 + 导出诊断日志 + 官网 + 关于版本）
                SettingsSection(title = stringResource(R.string.settings_group_support_about)) {
                    NavRow(
                        title = stringResource(R.string.settings_onboarding_replay),
                        onClick = onOpenOnboarding,
                    )
                    SubtleSettingsDivider()
                    NavRow(
                        title = stringResource(R.string.settings_diagnostics_export),
                        summary = stringResource(R.string.settings_diagnostics_summary),
                        onClick = { export.launch(exportName) },
                    )
                    SubtleSettingsDivider()
                    AboutRows(
                        updateManager = container.updateManager,
                        snackbar = snackbar,
                    )
                }

                Spacer(Modifier.navigationBarsPadding().height(116.dp))
            }
        }
    }
}

@Composable
private fun BrandHeaderCard(appInfo: AppInfo) {
    val appColors = LocalAppColors.current
    val versionPill = appInfo.versionName?.let { "v$it" }
        ?: stringResource(R.string.settings_version_unknown)

    BridgeBentoCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        highlighted = true,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Image(
                painter = painterResource(R.drawable.logo_wechatbridge),
                contentDescription = stringResource(R.string.app_name),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(
                        width = 0.75.dp,
                        color = appColors.surfaceTintBorder,
                        shape = RoundedCornerShape(14.dp),
                    ),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                            .border(0.75.dp, appColors.surfaceTintBorder, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = versionPill,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(12.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_privacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = appColors.onSurfaceMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageBentoTile(
    title: String,
    folder: FolderState,
    chooseDescription: String,
    rechooseDescription: String,
    clearDescription: String,
    onPick: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val connected = folder.status == TreeStatus.GRANTED
    val lost = folder.status == TreeStatus.LOST
    val statusText = when (folder.status) {
        null -> stringResource(R.string.settings_tree_checking)
        TreeStatus.NOT_CHOSEN -> stringResource(R.string.settings_tree_not_chosen)
        TreeStatus.LOST -> stringResource(R.string.settings_tree_lost)
        TreeStatus.GRANTED -> folder.name ?: stringResource(R.string.settings_tree_unnamed)
    }
    val dotColor = when {
        connected -> WeChatGreen
        lost -> MaterialTheme.colorScheme.error
        else -> appColors.onSurfaceMuted
    }
    val badgeBg = when {
        connected -> appColors.surfaceTint
        lost -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
        else -> appColors.surfaceSub
    }
    val badgeText = when {
        connected -> "已连接"
        lost -> stringResource(R.string.settings_tree_lost)
        folder.status == null -> stringResource(R.string.settings_tree_checking)
        else -> stringResource(R.string.settings_tree_not_chosen)
    }

    BridgeBentoCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        highlighted = connected,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 状态胶囊
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(badgeBg)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (connected) MaterialTheme.colorScheme.primary else if (lost) MaterialTheme.colorScheme.error else appColors.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (connected || lost) statusText else "点下方选择目录",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (lost) MaterialTheme.colorScheme.error else appColors.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val picked = folder.chosen
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(CircleShape)
                        .background(if (picked) appColors.surfaceSub else appColors.surfaceTint)
                        .border(
                            width = 0.75.dp,
                            color = if (picked) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f) else appColors.surfaceTintBorder,
                            shape = CircleShape,
                        )
                        .clickable(role = Role.Button, onClick = onPick)
                        .semantics {
                            contentDescription = if (picked) rechooseDescription else chooseDescription
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(if (picked) R.string.settings_tree_rechoose else R.string.settings_tree_choose),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (picked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                if (picked) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .clickable(onClick = onClear)
                            .semantics { contentDescription = clearDescription }
                            .padding(vertical = 3.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.settings_tree_clear),
                            style = MaterialTheme.typography.labelSmall,
                            color = appColors.onSurfaceMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactSubfolderPill(
    value: String,
    defaultSubfolder: String,
    label: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .height(40.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f), shape)
            .padding(horizontal = 11.dp)
            .semantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "子目录",
            style = MaterialTheme.typography.labelSmall,
            color = appColors.onSurfaceMuted,
            maxLines = 1,
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = defaultSubfolder,
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SectionLabel(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        color = LocalAppColors.current.onSurfaceMuted,
        modifier = Modifier.padding(horizontal = 6.dp),
    )
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(title = title)
        BridgeBentoCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            contentPadding = PaddingValues(0.dp),
            content = content,
        )
    }
}

@Composable
private fun SubtleSettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.75.dp,
        color = LocalAppColors.current.subtleDivider,
    )
}

@Composable
private fun messageText(message: SettingsMessage): String = stringResource(
    when (message) {
        SettingsMessage.LAST_ENTRY -> R.string.settings_entries_last_message
        SettingsMessage.FOLDER_REFUSED -> R.string.settings_tree_refused
        SettingsMessage.EXPORT_OK -> R.string.settings_diagnostics_ok
        SettingsMessage.EXPORT_FAILED -> R.string.settings_diagnostics_failed
    },
)

@Composable
private fun NavRow(
    title: String,
    summary: String? = null,
    trailingText: String? = null,
    trailingHighlight: Boolean = false,
    onClick: () -> Unit,
) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
            }
        }
        if (trailingText != null) {
            Text(
                trailingText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (trailingHighlight) FontWeight.SemiBold else FontWeight.Normal,
                color = if (trailingHighlight) MaterialTheme.colorScheme.primary else appColors.onSurfaceMuted,
            )
        }
        Icon(
            AppIcons.ChevronRight,
            contentDescription = null,
            tint = if (trailingHighlight) MaterialTheme.colorScheme.primary else appColors.onSurfaceMuted,
            modifier = Modifier.size(16.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RetentionRow(days: Int, onSelect: (Int) -> Unit) {
    val appColors = LocalAppColors.current
    // 已存的值不在选项里（别的端写的）时也列出来，免得看起来一个都没选。
    val options = if (days in RetentionOptions) RetentionOptions else listOf(days) + RetentionOptions

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_retention_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = retentionLabel(days),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in options) {
                val selected = option == days
                Surface(
                    shape = CircleShape,
                    color = if (selected) MaterialTheme.colorScheme.primary else appColors.surfaceSub,
                    border = if (selected) null else BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(role = Role.RadioButton) { onSelect(option) },
                ) {
                    Text(
                        text = retentionLabel(option),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun retentionLabel(days: Int): String =
    if (days <= 0) stringResource(R.string.settings_retention_forever) else stringResource(R.string.settings_retention_days, days)

@Composable
private fun EntrySwitch(title: String, summary: String, checked: Boolean, locked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = !locked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = LocalAppColors.current.onSurfaceMuted)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = !locked)
    }
}

@Composable
private fun NotificationRow(resumeTick: Int) {
    val context = LocalContext.current
    val appColors = LocalAppColors.current
    var requestedDenied by rememberSaveable { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }

    val runtimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    val permissionGranted = !runtimePermission || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    // 回到前台（resumeTick）或权限结果回来（tick）后重算。
    val enabled = remember(resumeTick, tick) { NotificationManagerCompat.from(context).areNotificationsEnabled() }
    val allowed = permissionGranted && enabled

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        tick++
        if (!granted) requestedDenied = true
    }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    stringResource(R.string.settings_notifications_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                if (!allowed) {
                    Text(
                        stringResource(
                            if (!permissionGranted) R.string.settings_notifications_denied
                            else R.string.settings_notifications_disabled,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (allowed) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(appColors.surfaceTint)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_notifications_granted),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        if (!allowed) {
            val rationale = context.findActivity()
                ?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ?: false
            val permanentlyDenied = requestedDenied && !rationale
            val canAsk = runtimePermission && !permissionGranted && !permanentlyDenied
            Box(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .clip(CircleShape)
                    .background(appColors.surfaceTint)
                    .border(0.75.dp, appColors.surfaceTintBorder, CircleShape)
                    .clickable(role = Role.Button) {
                        if (canAsk) launcher.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings(context)
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (canAsk) R.string.settings_notifications_request else R.string.settings_notifications_open_settings,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun AboutRows(
    updateManager: AppUpdateManager,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val info = remember { AppInfo.read(context) }
    val websiteUrl = stringResource(R.string.settings_website_url)
    val appColors = LocalAppColors.current
    val updateState by updateManager.state.collectAsStateWithLifecycle()
    val uiScope = rememberCoroutineScope()
    val needPermMsg = stringResource(R.string.settings_update_need_install_permission)
    val installFailedMsg = stringResource(R.string.settings_update_install_failed)
    var showSupportDialog by remember { mutableStateOf(false) }

    NavRow(
        title = stringResource(R.string.settings_website_title),
        summary = stringResource(R.string.settings_website_summary),
        onClick = { openUrl(context, websiteUrl) },
    )
    SubtleSettingsDivider()
    NavRow(
        title = stringResource(R.string.settings_support_title),
        summary = stringResource(R.string.settings_support_summary),
        onClick = { showSupportDialog = true },
    )
    if (showSupportDialog) {
        AlertDialog(
            onDismissRequest = { showSupportDialog = false },
            title = { Text(stringResource(R.string.settings_support_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.settings_support_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = appColors.onSurfaceMuted,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .border(
                                width = 0.75.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(R.drawable.qr_support_wechat),
                            contentDescription = stringResource(R.string.settings_support_qr_desc),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSupportDialog = false }) {
                    Text(stringResource(R.string.settings_support_close))
                }
            },
        )
    }
    SubtleSettingsDivider()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.settings_update_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                info.versionName?.let { stringResource(R.string.settings_version_value, it, info.versionCode) }
                    ?: stringResource(R.string.settings_version_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = appColors.onSurfaceMuted,
            )
        }

        when (val st = updateState) {
            UpdateState.Idle -> {
                Text(
                    text = stringResource(R.string.settings_update_channel_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_check),
                    onPrimary = { updateManager.checkForUpdates(manual = true) },
                )
            }
            UpdateState.Checking -> {
                Text(
                    text = stringResource(R.string.settings_update_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
            }
            UpdateState.UpToDate -> {
                Text(
                    text = stringResource(R.string.settings_update_up_to_date),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_check),
                    onPrimary = { updateManager.checkForUpdates(manual = true) },
                )
            }
            is UpdateState.Available -> {
                val channelName = stringResource(
                    if (st.channel == UpdateChannel.CNB) R.string.settings_update_channel_cnb
                    else R.string.settings_update_channel_github,
                )
                Text(
                    text = stringResource(R.string.settings_update_available, st.manifest.version, channelName),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (!st.manifest.notes.isNullOrBlank()) {
                    Text(
                        text = st.manifest.notes!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = appColors.onSurfaceMuted,
                    )
                }
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_download_now),
                    onPrimary = { updateManager.startDownload(st.manifest) },
                    secondaryLabel = st.manifest.lanzouUrl?.let { stringResource(R.string.settings_update_open_lanzou) },
                    onSecondary = st.manifest.lanzouUrl?.let { url -> { openUrl(context, url) } },
                )
            }
            is UpdateState.Downloading -> {
                val pct = (st.progress * 100).toInt().coerceIn(0, 100)
                Text(
                    text = stringResource(R.string.settings_update_downloading, st.manifest.version, pct),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
                LinearProgressIndicator(
                    progress = { st.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_cancel),
                    onPrimary = { updateManager.cancelDownload() },
                )
            }
            is UpdateState.Verifying -> {
                Text(
                    text = stringResource(R.string.settings_update_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
            }
            is UpdateState.ReadyToInstall -> {
                Text(
                    text = stringResource(R.string.settings_update_ready, st.manifest.version),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                )
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_install_now),
                    onPrimary = {
                        when (updateManager.launchInstaller(context, st.apkFile)) {
                            InstallLaunchResult.LAUNCHED -> Unit
                            InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION -> {
                                uiScope.launch { snackbar.showSnackbar(needPermMsg) }
                                updateManager.openUnknownSourcesSettings(context)
                            }
                            InstallLaunchResult.FAILED -> {
                                uiScope.launch { snackbar.showSnackbar(installFailedMsg) }
                            }
                        }
                    },
                )
            }
            is UpdateState.Error -> {
                val reasonText = when (st.reason) {
                    UpdateErrorKind.CHECK_FAILED -> stringResource(R.string.settings_update_err_check)
                    UpdateErrorKind.DOWNLOAD_FAILED -> stringResource(R.string.settings_update_err_download)
                    UpdateErrorKind.SHA256_MISMATCH -> stringResource(R.string.settings_update_err_sha256)
                    UpdateErrorKind.INSTALL_FAILED -> stringResource(R.string.settings_update_install_failed)
                }
                Text(
                    text = reasonText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Text(
                    text = stringResource(R.string.settings_update_lanzou_hint, st.lanzouPassword),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                )
                UpdateActionRow(
                    primaryLabel = stringResource(R.string.settings_update_retry),
                    onPrimary = { updateManager.checkForUpdates(manual = true) },
                    secondaryLabel = stringResource(R.string.settings_update_open_lanzou),
                    onSecondary = { openUrl(context, st.fallbackUrl) },
                )
            }
        }
    }
}

@Composable
private fun UpdateActionRow(
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val appColors = LocalAppColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(appColors.surfaceTint)
                .border(0.75.dp, appColors.surfaceTintBorder, CircleShape)
                .clickable(role = Role.Button, onClick = onPrimary)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (secondaryLabel != null && onSecondary != null) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(appColors.surfaceSub)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), CircleShape)
                    .clickable(role = Role.Button, onClick = onSecondary)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = secondaryLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

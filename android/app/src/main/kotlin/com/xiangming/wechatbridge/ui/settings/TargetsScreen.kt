package com.xiangming.wechatbridge.ui.settings

import android.annotation.SuppressLint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.ui.theme.LocalAppColors

/** 设置 → 目标管理：轻盈白卡列表，支持显示 / 隐藏、上下移动排序、默认格式及自定义 App。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val viewModel = viewModel { TargetsViewModel(container.preferences, ResolverTargetCatalog(container.targetResolver)) }
    val state by viewModel.state.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Text(
                        stringResource(R.string.targets_title),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { viewModel.openAddApp() },
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.targets_add_app)) },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "intro") {
                Text(
                    stringResource(R.string.targets_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            items(state.rows, key = { it.id }) { row ->
                TargetRowItem(
                    row = row,
                    onHidden = { viewModel.setHidden(row.id, it) },
                    onFormat = { viewModel.setFormat(row.id, it) },
                    onUp = { viewModel.moveUp(row.id) },
                    onDown = { viewModel.moveDown(row.id) },
                    onRemove = { viewModel.removeCustom(row.id) },
                )
            }
        }
    }

    state.addApp?.let { add ->
        AddAppDialog(
            state = add,
            onToggle = viewModel::toggleApp,
            onConfirm = { viewModel.confirmAddApp() },
            onDismiss = viewModel::dismissAddApp,
        )
    }
}

@Composable
private fun TargetRowItem(
    row: TargetRow,
    onHidden: (Boolean) -> Unit,
    onFormat: (DeliveryFormat) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val name = targetName(row.profile)
    val switchLabel = stringResource(R.string.targets_visible_switch, name)
    val appColors = LocalAppColors.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(appColors.surfaceSub)
                    .alpha(if (row.hidden) 0.45f else 1f),
                contentAlignment = Alignment.Center,
            ) {
                TargetLogo(row.profile, Modifier.size(30.dp))
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alpha(if (row.hidden) 0.5f else 1f),
                    )
                    if (row.isCustom) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(appColors.surfaceTint)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                stringResource(R.string.targets_custom_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                row.installed?.let { installed ->
                    Text(
                        stringResource(if (installed) R.string.targets_installed else R.string.targets_not_installed),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (installed) appColors.onSurfaceMuted else MaterialTheme.colorScheme.error,
                    )
                }
                if (row.formatOptions.isNotEmpty()) FormatPicker(row, onFormat)
            }
            Column(horizontalAlignment = Alignment.End) {
                Switch(
                    checked = !row.hidden,
                    onCheckedChange = { onHidden(!it) },
                    modifier = Modifier.semantics { contentDescription = switchLabel },
                )
                Row {
                    IconButton(onClick = onUp, enabled = row.canMoveUp, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Filled.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.targets_move_up, name),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = onDown, enabled = row.canMoveDown, modifier = Modifier.size(34.dp)) {
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.targets_move_down, name),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (row.isCustom) {
                        IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.targets_remove, name),
                                tint = appColors.onSurfaceMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormatPicker(row: TargetRow, onFormat: (DeliveryFormat) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
        ) {
            Text(
                stringResource(R.string.targets_format_label, formatLabel(row.format)),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                Icons.Filled.ArrowDropDown,
                contentDescription = stringResource(R.string.targets_format_menu_title),
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            row.formatOptions.forEach { format ->
                val label = formatLabel(format)
                DropdownMenuItem(
                    text = {
                        Text(if (format == row.defaultFormat) stringResource(R.string.targets_format_default_suffix, label) else label)
                    },
                    onClick = {
                        open = false
                        onFormat(format)
                    },
                )
            }
        }
    }
}

@Composable
private fun AddAppDialog(
    state: AddAppState,
    onToggle: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.targets_add_title)) },
        text = {
            Column {
                Text(stringResource(R.string.targets_add_message), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(8.dp))
                when {
                    state.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.targets_add_loading))
                    }
                    state.apps.isEmpty() -> Text(stringResource(R.string.targets_add_empty))
                    else -> LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(state.apps, key = { it.packageName }) { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().toggleable(
                                    value = app.packageName in state.selected,
                                    role = Role.Checkbox,
                                    onValueChange = { onToggle(app.packageName) },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = app.packageName in state.selected, onCheckedChange = null)
                                Column {
                                    Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = state.selected.isNotEmpty()) {
                Text(
                    if (state.selected.isEmpty()) {
                        stringResource(R.string.targets_add_confirm)
                    } else {
                        stringResource(R.string.targets_add_confirm_count, state.selected.size)
                    },
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

// ---- names and icons (private copies; the delivery panel keeps its own) ----

@SuppressLint("DiscouragedApi")
@Composable
private fun targetName(profile: TargetProfile): String {
    profile.label?.let { return it }
    val context = LocalContext.current
    val id = profile.displayNameKey?.let { context.resources.getIdentifier(it, "string", context.packageName) } ?: 0
    return if (id != 0) stringResource(id) else profile.id
}

@Composable
private fun formatLabel(format: DeliveryFormat): String = stringResource(
    when (format) {
        DeliveryFormat.ARCHIVE -> R.string.format_archive
        DeliveryFormat.TRANSCRIPT_AND_IMAGES -> R.string.format_transcriptAndImages
        DeliveryFormat.TRANSCRIPT_ONLY -> R.string.format_transcriptOnly
        DeliveryFormat.INLINE_TEXT -> R.string.format_inlineText
        DeliveryFormat.KNOWLEDGE_NOTE -> R.string.format_knowledgeNote
        DeliveryFormat.FOLDER -> R.string.format_folder
    },
)

@Composable
private fun TargetLogo(profile: TargetProfile, modifier: Modifier) {
    val logo = logoRes(profile.logo)
    if (logo != null) {
        Image(painterResource(logo), contentDescription = null, modifier = modifier)
    } else {
        Icon(
            genericIcon(profile.id),
            contentDescription = null,
            modifier = modifier.padding(2.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun logoRes(logo: String?): Int? = when (logo) {
    "logo_chatgpt" -> R.drawable.logo_chatgpt
    "logo_claude" -> R.drawable.logo_claude
    "logo_doubao" -> R.drawable.logo_doubao
    "logo_qwen" -> R.drawable.logo_qwen
    "logo_obsidian" -> R.drawable.logo_obsidian
    "logo_workbuddy" -> R.drawable.logo_workbuddy
    else -> null
}

private val FolderGlyph: ImageVector by lazy {
    ImageVector.Builder("Folder", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            addPathNodes("M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z"),
            fill = SolidColor(Color.Black),
        )
        .build()
}

private fun genericIcon(id: String): ImageVector = when (id) {
    "gemini" -> Icons.Filled.Star
    "yuanbao" -> Icons.Filled.Favorite
    "deepseek" -> Icons.Filled.Search
    "lark" -> Icons.Filled.Send
    "yuque" -> Icons.Filled.Create
    "minotes" -> Icons.Filled.Edit
    "folder" -> FolderGlyph
    else -> Icons.Filled.Share
}

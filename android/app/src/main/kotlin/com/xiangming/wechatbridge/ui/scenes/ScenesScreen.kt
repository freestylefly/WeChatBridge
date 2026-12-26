package com.xiangming.wechatbridge.ui.scenes

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeTopBarScrim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 场景：2 列 Bento 场景卡片墙、顶部状态胶囊、JSON 导入导出和已绑定群聊管理。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScenesScreen(
    onBack: () -> Unit,
    showBack: Boolean = false,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val viewModel: ScenesViewModel = viewModel { ScenesViewModel(container.sceneStore) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()

    val snackbar = remember { SnackbarHostState() }
    val notice = state.notice
    val noticeMessage = notice?.let { noticeText(it) }
    LaunchedEffect(notice) {
        if (noticeMessage != null) {
            snackbar.showSnackbar(noticeMessage)
            viewModel.consumeNotice()
        }
    }

    // 导出：先把 JSON 定下来，用户选好位置后再写；点击和写入之间场景改了也以点击时为准。
    var pendingExport by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri != null && export != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { SceneFiles.writeText(resolver, uri, export.first) }
                    viewModel.exportDone(export.second)
                } catch (e: Exception) {
                    viewModel.exportFailed(e.message)
                }
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val text = withContext(Dispatchers.IO) { SceneFiles.readText(resolver, uri) }
                    viewModel.importJson(listOf(text))
                } catch (e: Exception) {
                    viewModel.importFailed(e.message)
                }
            }
        }
    }
    val exportFilename = stringResource(R.string.scenes_export_filename)

    var menuOpen by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }

    val draft = state.editor
    if (draft != null) {
        SceneEditor(
            draft = draft,
            onChange = viewModel::updateDraft,
            onSave = viewModel::saveDraft,
            onCopy = { draft.sceneId?.let(viewModel::copyOfficial) },
            onBack = viewModel::dismissEditor,
        )
        return
    }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val totalCount = state.official.size + state.mine.size
    val enabledCount = state.official.count { it.enabled } + state.mine.count { it.enabled }
    val listState = rememberLazyListState()
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }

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
                                stringResource(R.string.nav_scenes),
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
                        actions = {
                            IconButton(onClick = viewModel::startNew) {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = stringResource(R.string.scenes_new),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(
                                        Icons.Filled.MoreVert,
                                        contentDescription = stringResource(R.string.scenes_menu_more),
                                    )
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.scenes_menu_import)) },
                                        onClick = {
                                            menuOpen = false
                                            importLauncher.launch(arrayOf("*/*"))
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.scenes_menu_export)) },
                                        enabled = state.mine.isNotEmpty(),
                                        onClick = {
                                            menuOpen = false
                                            val text = viewModel.exportText()
                                            if (text == null) {
                                                viewModel.exportEmpty()
                                            } else {
                                                pendingExport = text to viewModel.exportCount()
                                                exportLauncher.launch(exportFilename)
                                            }
                                        },
                                    )
                                }
                            }
                        },
                    )
            },
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(bottom = 84.dp),
                )
            },
        ) { padding ->
            if (!state.loaded) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
                return@Scaffold
            }
            val officialRows = remember(state.official) { state.official.chunked(2) }
            val mineRows = remember(state.mine) { state.mine.chunked(2) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding()),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 6.dp,
                    bottom = 116.dp + navBarBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 顶部轻玻璃状态胶囊条
                item(key = "status-bar") {
                    ScenesStatusBar(
                        enabledCount = enabledCount,
                        totalCount = totalCount,
                    )
                }

                // ① 官方场景 2 列 Bento 卡片墙
                item(key = "header-official") {
                    SectionHeader(
                        title = stringResource(R.string.scenes_section_official),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                items(
                    items = officialRows,
                    key = { row -> "official-${row.joinToString("-") { it.id }}" },
                ) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        for (scene in row) {
                            SceneBentoCard(
                                scene = scene,
                                onOpen = { viewModel.startEdit(scene.id) },
                                onToggle = { viewModel.setEnabled(scene.id, it) },
                                // 官方场景为奇数个时，末项撑满整行，不留右侧空白。
                                modifier = Modifier.weight(1f, fill = row.size == 1),
                            )
                        }
                    }
                }

                // ② 我的场景 2 列 Bento 卡片墙
                item(key = "header-mine") {
                    SectionHeader(
                        title = stringResource(R.string.scenes_section_mine),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                if (state.mine.isEmpty()) {
                    item(key = "mine-empty") {
                        BridgeBentoCard(
                            cornerRadius = 20.dp,
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(
                                stringResource(R.string.scenes_mine_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            )
                        }
                    }
                } else {
                    items(
                        items = mineRows,
                        key = { row -> "mine-${row.joinToString("-") { it.id }}" },
                    ) { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for (scene in row) {
                                SceneBentoCard(
                                    scene = scene,
                                    onOpen = { viewModel.startEdit(scene.id) },
                                    onToggle = { viewModel.setEnabled(scene.id, it) },
                                    onDelete = { deleting = scene.id },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                item(key = "mine-new") {
                    BridgeBentoCard(
                        cornerRadius = 18.dp,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                        onClick = viewModel::startNew,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                stringResource(R.string.scenes_new),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                // ③ 已绑定群聊卡片区
                item(key = "group-bindings") {
                    Column(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SectionHeader(stringResource(R.string.scenes_section_groups))
                        BridgeBentoCard(
                            cornerRadius = 20.dp,
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            if (state.groups.isEmpty()) {
                                Text(
                                    stringResource(R.string.scenes_groups_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                )
                            } else {
                                state.groups.forEachIndexed { index, group ->
                                    if (index > 0) SubtleCardDivider()
                                    GroupBindingRow(
                                        group = group,
                                        onUnbind = { viewModel.unbind(group.displayName, it) },
                                        onUnbindAll = { viewModel.unbindAll(group.displayName) },
                                    )
                                }
                            }
                        }
                        if (state.groups.isNotEmpty()) {
                            SectionFooter(stringResource(R.string.scenes_groups_footer))
                        }
                    }
                }
                }
                // 覆盖内容区顶部边界，滚动时柔和淡出，避免首张卡片被硬裁切。
                BridgeTopBarScrim(
                    visible = scrolled,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
        }
    }

    val pendingDelete = deleting?.let { id -> state.mine.firstOrNull { it.id == id } }
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.scenes_delete_title)) },
            text = { Text(stringResource(R.string.scenes_delete_message, pendingDelete.name)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    viewModel.delete(pendingDelete.id)
                }) { Text(stringResource(R.string.scenes_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

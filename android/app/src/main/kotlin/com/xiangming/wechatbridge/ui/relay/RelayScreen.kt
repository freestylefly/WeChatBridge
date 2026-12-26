package com.xiangming.wechatbridge.ui.relay

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.bubble.OverlayPermission
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.ContentStreamItem
import com.xiangming.wechatbridge.receive.DropDestination
import com.xiangming.wechatbridge.receive.message
import com.xiangming.wechatbridge.ui.drop.DropResultsEffect
import com.xiangming.wechatbridge.ui.drop.DropTargetBox
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgeTopBarScrim
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.KindFileColor
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import com.xiangming.wechatbridge.ui.theme.pressScale
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** 中转站列表。参数签名由 AppNav 固定。 */
@Composable
fun RelayScreen(
    onOpenBatch: (batchId: String) -> Unit,
    onDeliver: (batchIds: List<String>) -> Unit,
    onOpenCollection: (collectionId: String) -> Unit,
    onOpenScenes: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    val viewModel = viewModel { RelayViewModel(container.relayStore, container.uriImporter, container.appScope) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val allEntries by container.relayStore.entries.collectAsStateWithLifecycle()
    val allCollections by container.relayStore.collections.collectAsStateWithLifecycle()
    val undeliveredCount = remember(allEntries) { allEntries.count { !it.isDelivered } }
    val collectingCount = remember(allCollections, allEntries) {
        val entryIds = allEntries.mapTo(mutableSetOf()) { it.id }
        allCollections.count { collection -> collection.batchIDs.any { it in entryIds } }
    }

    val bubbleEnabled by container.bubbleSettings.enabled.collectAsStateWithLifecycle()
    var canDrawOverlay by remember { mutableStateOf(OverlayPermission.canDraw(context)) }
    var pendingBubbleEnable by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = context.resources

    LifecycleResumeEffect(Unit) {
        val granted = OverlayPermission.canDraw(context)
        canDrawOverlay = granted
        if (pendingBubbleEnable && granted) {
            pendingBubbleEnable = false
            container.bubbleSettings.setEnabled(true)
            BubbleService.sync(context)
        } else if (pendingBubbleEnable) {
            pendingBubbleEnable = false
        }
        onPauseOrDispose {}
    }

    val bubbleActive = bubbleEnabled && canDrawOverlay

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importFiles(uris.map { ContentStreamItem(context.contentResolver, it, null) })
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { event ->
            when (event) {
                is RelayEvent.Deleted -> showUndo(
                    snackbarHostState,
                    resources.getString(R.string.relay_deleted, event.count),
                    resources.getString(R.string.relay_undo),
                    onUndo = viewModel::undoDelete,
                )
                is RelayEvent.Imported ->
                    snackbarHostState.showSnackbar(resources.getString(R.string.relay_imported, event.itemCount))
                is RelayEvent.ImportFailed ->
                    snackbarHostState.showSnackbar(event.failure.message(resources), duration = SnackbarDuration.Long)
                RelayEvent.ClipboardEmpty ->
                    snackbarHostState.showSnackbar(resources.getString(R.string.relay_clipboard_empty))
                is RelayEvent.Error -> snackbarHostState.showSnackbar(
                    resources.getString(R.string.relay_error, event.message ?: resources.getString(R.string.relay_error_unknown)),
                    duration = SnackbarDuration.Long,
                )
            }
        }
    }

    DropResultsEffect(snackbarHostState)

    // Small window / split screen: files, images, text and links dragged in from another app become a batch.
    DropTargetBox(destination = DropDestination.Relay, modifier = Modifier.fillMaxSize()) {
        RelayContent(
            state = state,
            snackbarHostState = snackbarHostState,
            onFilter = viewModel::setFilter,
            onQueryChange = viewModel::setQuery,
            onOpenEntry = { id -> onOpenBatch(id.toString()) },
            onToggle = viewModel::toggle,
            onSelectAll = viewModel::selectAll,
            onClearSelection = viewModel::clearSelection,
            onDeliverSelected = { onDeliver(viewModel.takeSelectionForDelivery()) },
            onDeleteSelected = viewModel::deleteSelected,
            onOpenCollection = { id -> onOpenCollection(id.toString()) },
            onDeliverCollection = { ids -> onDeliver(ids.map(UUID::toString)) },
            onOpenScenes = onOpenScenes,
            onOpenSettings = onOpenSettings,
            onImportFiles = { picker.launch(arrayOf("*/*")) },
            onImportClipboard = { viewModel.importText(readClipboardText(context)) },
            undeliveredCount = undeliveredCount,
            collectingCount = collectingCount,
            bubbleActive = bubbleActive,
            onToggleBubble = {
                if (bubbleActive) {
                    container.bubbleSettings.setEnabled(false)
                    BubbleService.sync(context)
                } else if (OverlayPermission.canDraw(context)) {
                    canDrawOverlay = true
                    container.bubbleSettings.setEnabled(true)
                    BubbleService.sync(context)
                } else {
                    pendingBubbleEnable = true
                    val launched = runCatching {
                        context.startActivity(OverlayPermission.settingsIntent(context))
                        true
                    }.getOrDefault(false)
                    if (!launched) {
                        pendingBubbleEnable = false
                        scope.launch {
                            snackbarHostState.showSnackbar(resources.getString(R.string.relay_bubble_permission_hint))
                        }
                    }
                }
            },
            onDeliverSingle = { id -> onDeliver(listOf(id.toString())) },
        )
    }
}

/** The undo toast closes with the store's undo window: after that the files are really gone. */
private suspend fun showUndo(host: SnackbarHostState, message: String, undo: String, onUndo: () -> Unit) {
    coroutineScope {
        val timer = launch {
            delay(RelayStore.UNDO_WINDOW)
            host.currentSnackbarData?.dismiss()
        }
        val result = host.showSnackbar(message, actionLabel = undo, withDismissAction = false, duration = SnackbarDuration.Indefinite)
        timer.cancel()
        if (result == SnackbarResult.ActionPerformed) onUndo()
    }
}

private fun readClipboardText(context: Context): String? {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 } ?: return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

/** Stateless body of the screen, so previews can drive it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RelayContent(
    state: RelayUiState,
    snackbarHostState: SnackbarHostState,
    onFilter: (RelayFilter) -> Unit,
    onQueryChange: (String) -> Unit = {},
    onOpenEntry: (UUID) -> Unit,
    onToggle: (UUID) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDeliverSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    onOpenCollection: (UUID) -> Unit,
    onDeliverCollection: (List<UUID>) -> Unit,
    onOpenScenes: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onImportFiles: () -> Unit,
    onImportClipboard: () -> Unit,
    now: Instant = Instant.now(),
    undeliveredCount: Int = state.entries.count { !it.isDelivered },
    collectingCount: Int = state.collections.size,
    bubbleActive: Boolean = false,
    onToggleBubble: () -> Unit = {},
    onDeliverSingle: (UUID) -> Unit = {},
) {
    val resources = LocalContext.current.resources
    val zone = remember { ZoneId.systemDefault() }
    val cardText = remember(resources, now, zone) { RelayCardText(resources, now, zone) }

    var manualSelecting by remember { mutableStateOf(false) }
    var showAddSheet by remember { mutableStateOf(false) }
    // Saved, not just remembered: after a rotation the bar must still be there for the keyword
    // the view model kept, or the list would stay narrowed with nothing showing why.
    var searchActive by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }

    LaunchedEffect(searchActive) {
        if (!searchActive) listState.animateScrollToItem(0)
    }

    val isSelecting = state.selecting || manualSelecting
    val searchOn = searchActive && !isSelecting

    fun exitSelection() {
        manualSelecting = false
        onClearSelection()
    }

    fun collapseSearch() {
        searchActive = false
        onQueryChange("")
    }

    // 多选态优先退出；再按一次才收起搜索（搜索开着时进入多选也成立）。
    BackHandler(enabled = searchOn, onBack = ::collapseSearch)
    BackHandler(enabled = isSelecting, onBack = ::exitSelection)

    Box(modifier = Modifier.fillMaxSize()) {
        BridgeAmbientBackdrop()
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                AnimatedContent(
                        targetState = when {
                            isSelecting -> RelayTopBarMode.Selecting
                            searchActive -> RelayTopBarMode.Search
                            else -> RelayTopBarMode.Normal
                        },
                        transitionSpec = {
                            fadeIn(tween(AppMotion.TAB_FADE_MS)) togetherWith fadeOut(tween(90))
                        },
                        label = "relayTopBar",
                    ) { mode ->
                        when (mode) {
                            RelayTopBarMode.Selecting -> SelectionTopBar(
                                selectedCount = state.selection.size,
                                onCancel = ::exitSelection,
                                onSelectAll = onSelectAll,
                            )
                            RelayTopBarMode.Search -> RelaySearchBar(
                                query = state.query,
                                onQueryChange = onQueryChange,
                                onCollapse = ::collapseSearch,
                            )
                            RelayTopBarMode.Normal -> RelayHeaderBar(
                                bubbleActive = bubbleActive,
                                onToggleBubble = onToggleBubble,
                                onOpenAdd = { showAddSheet = true },
                                onOpenSearch = { searchActive = true },
                            )
                        }
                    }
            },
            bottomBar = {
                AnimatedVisibility(
                    visible = isSelecting,
                    enter = slideInVertically(tween(220)) { it } + fadeIn(tween(150)),
                    exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(120)),
                ) {
                    SelectionBar(
                        selectedCount = state.selection.size,
                        hasSelection = state.selection.isNotEmpty(),
                        onDeliver = {
                            manualSelecting = false
                            onDeliverSelected()
                        },
                        onDelete = {
                            manualSelecting = false
                            onDeleteSelected()
                        },
                    )
                }
            },
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.navigationBarsPadding().padding(bottom = 88.dp),
                )
            },
        ) { padding ->
            Column(modifier = Modifier.padding(padding).fillMaxSize()) {
                if (state.importing) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        trackColor = LocalAppColors.current.primarySoft,
                    )
                }
                when {
                    state.isEmpty -> EmptyRelay(modifier = Modifier.weight(1f))
                    else -> {
                        Box(modifier = Modifier.weight(1f)) {
                            RelayList(
                                state = state,
                                isSelecting = isSelecting,
                                searchActive = searchActive,
                                listState = listState,
                                undeliveredCount = undeliveredCount,
                                collectingCount = collectingCount,
                                cardText = cardText,
                                onSelectFilter = {
                                    manualSelecting = false
                                    onFilter(it)
                                },
                                onEnterSelect = { manualSelecting = true },
                                onClearQuery = { onQueryChange("") },
                                onOpenEntry = onOpenEntry,
                                onToggle = onToggle,
                                onDeliverSingle = onDeliverSingle,
                                onOpenCollection = onOpenCollection,
                                onDeliverCollection = onDeliverCollection,
                                modifier = Modifier.fillMaxSize(),
                            )
                            // 顶栏与列表之间有 Scaffold 裁切边界；渐变必须覆盖内容区，而不是画在顶栏里。
                            BridgeTopBarScrim(
                                visible = scrolled,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        AddImportSheet(
            onDismiss = { showAddSheet = false },
            onImportFiles = {
                showAddSheet = false
                onImportFiles()
            },
            onImportClipboard = {
                showAddSheet = false
                onImportClipboard()
            },
        )
    }
}

/** 顶栏的三种形态：普通（含搜索入口）、关键词搜索、多选。 */
private enum class RelayTopBarMode { Normal, Search, Selecting }

@Composable
private fun RelayHeaderBar(
    bubbleActive: Boolean,
    onToggleBubble: () -> Unit,
    onOpenAdd: () -> Unit,
    onOpenSearch: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.nav_relay),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        BubbleQuickChip(active = bubbleActive, onClick = onToggleBubble)
        Spacer(Modifier.width(10.dp))
        SearchIconButton(onClick = onOpenSearch)
        Spacer(Modifier.width(10.dp))
        AddIconButton(onClick = onOpenAdd)
    }
}

/** 顶栏搜索入口：与「+」同款的轻盈白卡小方块。 */
@Composable
private fun SearchIconButton(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val description = stringResource(R.string.relay_search)
    val shape = RoundedCornerShape(12.dp)

    Surface(
        modifier = Modifier
            .size(36.dp)
            .pressScale(interactionSource, targetScale = 0.92f)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, appColors.subtleDivider),
        shadowElevation = if (appColors.isDark) 0.dp else 1.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.Search,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * 搜索态顶栏：轻盈圆角输入框 + 一键清空 + 收起。
 * 打开即聚焦并弹起键盘；收起时清空搜索词，列表恢复全部。
 */
@Composable
internal fun RelaySearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onCollapse: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val focusRequester = remember { FocusRequester() }
    val clearLabel = stringResource(R.string.relay_search_clear)

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.weight(1f).height(40.dp),
            shape = RoundedCornerShape(20.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, appColors.subtleDivider),
            shadowElevation = if (appColors.isDark) 0.dp else 1.dp,
        ) {
            Row(
                modifier = Modifier.padding(start = 13.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = AppIcons.Search,
                    contentDescription = null,
                    tint = appColors.onSurfaceMuted,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.relay_search_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = appColors.onSurfaceMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier
                            .size(30.dp)
                            .semantics { contentDescription = clearLabel },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = null,
                            tint = appColors.onSurfaceMuted,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
        TextButton(
            onClick = onCollapse,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = stringResource(R.string.relay_search_collapse),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BubbleQuickChip(active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor by animateColorAsState(
        targetValue = if (active) appColors.surfaceTint else colors.surface,
        animationSpec = tween(180),
        label = "bubbleChipBg",
    )
    val dotColor by animateColorAsState(
        targetValue = if (active) colors.primary else appColors.onSurfaceMuted,
        animationSpec = tween(180),
        label = "bubbleChipDot",
    )
    val textColor by animateColorAsState(
        targetValue = if (active) colors.primary else colors.onSurfaceVariant,
        animationSpec = tween(180),
        label = "bubbleChipText",
    )
    val borderColor = if (active) appColors.surfaceTintBorder else appColors.subtleDivider

    Surface(
        modifier = Modifier
            .pressScale(interactionSource, targetScale = 0.94f)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Switch,
                onClick = onClick,
            ),
        shape = CircleShape,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = if (appColors.isDark || active) 0.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = stringResource(R.string.relay_bubble_chip),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = textColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun AddIconButton(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val description = stringResource(R.string.relay_add)
    val shape = RoundedCornerShape(12.dp)

    Surface(
        modifier = Modifier
            .size(36.dp)
            .pressScale(interactionSource, targetScale = 0.92f)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = description },
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.dp, appColors.subtleDivider),
        shadowElevation = if (appColors.isDark) 0.dp else 1.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = colors.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    onCancel: () -> Unit,
    onSelectAll: () -> Unit,
) {
    val description = stringResource(R.string.relay_clear_selection)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onCancel,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Text(
            text = stringResource(R.string.relay_selected_count, selectedCount),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        TextButton(onClick = onSelectAll) {
            Text(
                text = stringResource(R.string.relay_select_all),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun RelayBentoOverview(
    selectedFilter: RelayFilter,
    undeliveredCount: Int,
    collectingCount: Int,
    totalCount: Int,
    onSelectFilter: (RelayFilter) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val isUndeliveredActive = selectedFilter == RelayFilter.UNDELIVERED
    val isCollectingMode = collectingCount > 0
    val isCollectingActive = selectedFilter == RelayFilter.COLLECTING

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 左卡：待投递（品牌绿柔和顶光，点击在「未投递 / 全部」之间切换）
        BridgeBentoCard(
            modifier = Modifier.weight(1f),
            cornerRadius = 20.dp,
            highlighted = true,
            contentPadding = PaddingValues(14.dp),
            onClick = {
                onSelectFilter(
                    if (isUndeliveredActive) RelayFilter.ALL else RelayFilter.UNDELIVERED,
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "待投递",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (isUndeliveredActive) colors.primary else appColors.primarySoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.ArrowRight,
                        contentDescription = null,
                        tint = if (isUndeliveredActive) Color.White else colors.primary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = undeliveredCount.toString(),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = colors.primary,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isUndeliveredActive) "已筛选 · 点此看全部" else "点击只看待投递",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = appColors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // 右卡：收集中批次数（有收集时）或全部记录总数
        BridgeBentoCard(
            modifier = Modifier.weight(1f),
            cornerRadius = 20.dp,
            highlighted = false,
            contentPadding = PaddingValues(14.dp),
            onClick = {
                if (isCollectingMode) {
                    onSelectFilter(if (isCollectingActive) RelayFilter.ALL else RelayFilter.COLLECTING)
                } else {
                    onSelectFilter(RelayFilter.ALL)
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isCollectingMode) "收集中" else "全部记录",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (isCollectingMode && isCollectingActive) {
                                colors.primary
                            } else if (isCollectingMode) {
                                appColors.primarySoft
                            } else {
                                appColors.surfaceSub
                            },
                        )
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isCollectingMode) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(if (isCollectingActive) Color.White else colors.primary),
                        )
                    }
                    Text(
                        text = if (isCollectingMode) {
                            stringResource(R.string.relay_status_collecting)
                        } else {
                            stringResource(R.string.relay_filter_all)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = when {
                            isCollectingMode && isCollectingActive -> Color.White
                            isCollectingMode -> colors.primary
                            else -> colors.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = (if (isCollectingMode) collectingCount else totalCount).toString(),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 28.sp,
                    lineHeight = 32.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = colors.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (isCollectingMode) {
                    if (isCollectingActive) "已筛选 · 点此看全部" else "分批收集进行中"
                } else {
                    "累计中转批次"
                },
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = appColors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FilterBar(
    selected: RelayFilter,
    undeliveredCount: Int,
    canSelect: Boolean,
    onSelectFilter: (RelayFilter) -> Unit,
    onEnterSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BridgeGlassSurface(
            modifier = Modifier.weight(1f),
            shape = CircleShape,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (filter in RelayFilter.entries) {
                    val isSelected = filter == selected
                    val label = when (filter) {
                        RelayFilter.ALL -> stringResource(R.string.relay_filter_all)
                        RelayFilter.UNDELIVERED -> if (undeliveredCount > 0) {
                            stringResource(R.string.relay_filter_undelivered_count, undeliveredCount)
                        } else {
                            stringResource(R.string.relay_filter_undelivered)
                        }
                        RelayFilter.COLLECTING -> stringResource(R.string.relay_filter_collecting)
                    }
                    val pillColor by animateColorAsState(
                        targetValue = if (isSelected) colors.primary else Color.Transparent,
                        animationSpec = tween(160),
                        label = "segmentPill",
                    )
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) Color.White else colors.onSurfaceVariant,
                        animationSpec = tween(150),
                        label = "segmentText",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(pillColor)
                            .clickable(role = Role.Tab) { onSelectFilter(filter) }
                            .semantics { this.selected = isSelected }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        TextButton(
            onClick = onEnterSelect,
            enabled = canSelect,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = stringResource(R.string.relay_action_select),
                style = MaterialTheme.typography.labelLarge,
                color = if (canSelect) colors.primary else appColors.onSurfaceMuted,
            )
        }
    }
}

@Composable
private fun RelayList(
    state: RelayUiState,
    isSelecting: Boolean,
    searchActive: Boolean,
    listState: LazyListState,
    undeliveredCount: Int,
    collectingCount: Int,
    cardText: RelayCardText,
    onSelectFilter: (RelayFilter) -> Unit,
    onEnterSelect: () -> Unit,
    onClearQuery: () -> Unit,
    onOpenEntry: (UUID) -> Unit,
    onToggle: (UUID) -> Unit,
    onDeliverSingle: (UUID) -> Unit,
    onOpenCollection: (UUID) -> Unit,
    onDeliverCollection: (List<UUID>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 116.dp + navBottom),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!isSelecting) {
            // 搜索态连空白关键词也收起统计卡，给键盘上方的结果留出空间。
            if (!searchActive && state.query.isBlank()) {
                item(key = "bento-overview") {
                    RelayBentoOverview(
                        selectedFilter = state.filter,
                        undeliveredCount = undeliveredCount,
                        collectingCount = collectingCount,
                        totalCount = state.totalCount,
                        onSelectFilter = onSelectFilter,
                    )
                }
            }
            item(key = "filter-bar") {
                FilterBar(
                    selected = state.filter,
                    undeliveredCount = undeliveredCount,
                    canSelect = state.entries.isNotEmpty(),
                    onSelectFilter = onSelectFilter,
                    onEnterSelect = onEnterSelect,
                )
            }
        }
        if (state.entries.isEmpty() && state.collections.isEmpty()) {
            item(key = "empty-result") {
                if (state.query.isNotBlank()) {
                    EmptySearch(
                        keyword = state.query.trim(),
                        onClear = onClearQuery,
                    )
                } else {
                    EmptyFiltered()
                }
            }
        } else {
            items(state.collections, key = { "collection-${it.collection.id}" }) { model ->
                CollectionCard(
                    model = model,
                    text = cardText,
                    enabled = !isSelecting,
                    onOpen = { onOpenCollection(model.collection.id) },
                    onDeliver = { onDeliverCollection(model.batchIds) },
                    modifier = Modifier.animateItem(),
                )
            }
            items(state.entries, key = { it.id }) { entry ->
                RelayCard(
                    entry = entry,
                    text = cardText,
                    selecting = isSelecting,
                    selected = entry.id in state.selection,
                    onClick = { if (isSelecting) onToggle(entry.id) else onOpenEntry(entry.id) },
                    onLongClick = { if (!isSelecting) onToggle(entry.id) },
                    onDeliverSingle = { onDeliverSingle(entry.id) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/** 多选悬浮玻璃操作胶囊条：删除按钮 + 已选计数 + 品牌绿合并投递胶囊。 */
@Composable
private fun SelectionBar(
    selectedCount: Int,
    hasSelection: Boolean,
    onDeliver: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val deleteInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 92.dp),
    ) {
        BridgeGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = CircleShape,
            shadowElevation = 14.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .height(42.dp)
                        .alpha(if (hasSelection) 1f else 0.42f)
                        .pressScale(deleteInteraction, targetScale = 0.95f)
                        .clip(CircleShape)
                        .background(colors.error.copy(alpha = 0.12f))
                        .clickable(
                            enabled = hasSelection,
                            interactionSource = deleteInteraction,
                            indication = LocalIndication.current,
                            role = Role.Button,
                            onClick = onDelete,
                        )
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.relay_action_delete),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.error,
                        maxLines = 1,
                    )
                }

                Spacer(Modifier.weight(1f))

                BridgePrimaryCapsuleButton(
                    text = stringResource(R.string.relay_action_merge_deliver),
                    onClick = onDeliver,
                    enabled = hasSelection,
                    height = 42.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddImportSheet(
    onDismiss: () -> Unit,
    onImportFiles: () -> Unit,
    onImportClipboard: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.relay_add_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            ImportSheetRow(
                icon = AppIcons.FileAttachment,
                tint = KindFileColor,
                title = stringResource(R.string.relay_import_files),
                subtitle = stringResource(R.string.relay_import_files_desc),
                onClick = onImportFiles,
            )
            ImportSheetRow(
                icon = AppIcons.NoteDocument,
                tint = KindNoteColor,
                title = stringResource(R.string.relay_import_clipboard),
                subtitle = stringResource(R.string.relay_import_clipboard_desc),
                onClick = onImportClipboard,
            )
        }
    }
}

@Composable
private fun ImportSheetRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interactionSource, targetScale = 0.98f)
            .clip(shape)
            .background(appColors.surfaceSub)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(tint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = AppIcons.ChevronRight,
            contentDescription = null,
            tint = appColors.onSurfaceMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** Nothing at all yet: say how things get here. */
@Composable
private fun EmptyRelay(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 110.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(appColors.surfaceTint)
                .border(1.dp, appColors.surfaceTintBorder, RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = AppIcons.NavRelay,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(30.dp),
            )
        }
        Text(
            stringResource(R.string.relay_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.onBackground,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            stringResource(R.string.relay_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            stringResource(R.string.relay_empty_body_more),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun EmptyFiltered(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            stringResource(R.string.relay_empty_filtered),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 搜索进行中但没有命中：提示换词或清空，与整体空状态区分。 */
/** 搜索无结果：回显关键词，并给一个直接清空的出口。 */
@Composable
private fun EmptySearch(keyword: String, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(appColors.surfaceTint)
                .border(1.dp, appColors.surfaceTintBorder, RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = AppIcons.Search,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            stringResource(R.string.relay_search_empty_title, keyword),
            style = MaterialTheme.typography.titleLarge,
            color = colors.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        TextButton(onClick = onClear, modifier = Modifier.padding(top = 4.dp)) {
            Text(
                stringResource(R.string.relay_search_clear),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
            )
        }
    }
}

// region Previews

@Composable
private fun PreviewContent(state: RelayUiState) {
    RelayContent(
        state = state,
        snackbarHostState = remember { SnackbarHostState() },
        onFilter = {},
        onOpenEntry = {},
        onToggle = {},
        onSelectAll = {},
        onClearSelection = {},
        onDeliverSelected = {},
        onDeleteSelected = {},
        onOpenCollection = {},
        onDeliverCollection = {},
        onOpenScenes = {},
        onOpenSettings = {},
        onImportFiles = {},
        onImportClipboard = {},
        now = Instant.parse("2026-11-24T10:00:00Z"),
        undeliveredCount = 2,
        bubbleActive = true,
    )
}

@Preview(name = "空状态", showBackground = true, heightDp = 640)
@Composable
private fun EmptyPreview() = WeChatBridgeTheme { PreviewContent(RelayUiState()) }

@Preview(name = "三种卡片", showBackground = true, heightDp = 640)
@Composable
private fun ListPreview() = WeChatBridgeTheme {
    val chat = previewEntry(previewChat, targetName = "Claude", delivered = true)
    PreviewContent(
        RelayUiState(
            entries = listOf(
                chat,
                previewEntry(previewLink, itemNames = listOf("分享的链接.txt")),
                previewEntry(previewFiles, itemNames = listOf("报告.pdf", "截图.png"), collecting = true),
            ),
            totalCount = 3,
        ),
    )
}

@Preview(name = "搜索无结果", showBackground = true, heightDp = 640)
@Composable
private fun SearchEmptyPreview() = WeChatBridgeTheme {
    PreviewContent(RelayUiState(totalCount = 2, query = "不存在的关键词"))
}

@Preview(name = "多选", showBackground = true, heightDp = 640)
@Composable
private fun SelectingPreview() = WeChatBridgeTheme {
    val chat = previewEntry(previewChat)
    PreviewContent(
        RelayUiState(
            entries = listOf(chat, previewEntry(previewLink, itemNames = listOf("分享的链接.txt"))),
            totalCount = 2,
            selection = setOf(chat.id),
        ),
    )
}

// endregion

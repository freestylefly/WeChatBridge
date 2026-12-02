package com.xiangming.wechatbridge.ui.detail

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.ui.theme.BridgeAmbientBackdrop
import com.xiangming.wechatbridge.ui.theme.BridgeGlassSurface
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** 批次详情：把一批分享读回成它原本的样子（聊天气泡 / 全文 / 文件清单）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    batchId: String,
    onBack: () -> Unit,
    onDeliver: (batchId: String) -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    // relayStore 首次取用时会把 RelayFiles.root 指向 cacheDir/Relay，解压目录因此固定。
    val viewModel: DetailViewModel = viewModel(key = "detail-$batchId") {
        DetailViewModel(batchId, container.relayStore.entries)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var viewingPath by rememberSaveable { mutableStateOf<String?>(null) }
    val openFailed = stringResource(R.string.detail_open_failed)
    val copiedMessage = stringResource(R.string.detail_copied)
    val copyUnavailable = stringResource(R.string.detail_copy_unavailable)
    val appColors = LocalAppColors.current

    val openUrl: (String) -> Unit = { url ->
        if (!DetailLinks.openUrl(context, url)) scope.launch { snackbar.showSnackbar(openFailed) }
    }
    val openFile: (File, String) -> Unit = { file, name ->
        scope.launch {
            val intent = withContext(Dispatchers.IO) { DetailLinks.viewIntent(context, file, name, batchId) }
            if (intent == null || !DetailLinks.start(context, intent)) snackbar.showSnackbar(openFailed)
        }
    }
    val copyFullText: () -> Unit = {
        val plain = extractPlainText(state.content)
        if (plain.isNullOrBlank()) {
            scope.launch { snackbar.showSnackbar(copyUnavailable) }
        } else {
            val clipboard = context.getSystemService<ClipboardManager>()
            val ok = runCatching {
                clipboard?.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL_DETAIL, plain))
            }.isSuccess && clipboard != null
            scope.launch { snackbar.showSnackbar(if (ok) copiedMessage else copyUnavailable) }
        }
    }

    val subtitle = detailSubtitle(state.source, state.content)
    val showBottomBar = state.content !is DetailContent.Loading && state.content !is DetailContent.Missing

    Box(modifier = Modifier.fillMaxSize()) {
        BridgeAmbientBackdrop()
        Scaffold(
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                state.title ?: stringResource(R.string.detail_title_default),
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle != null) {
                                Text(
                                    subtitle,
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
                )
            },
            bottomBar = {
                if (showBottomBar) {
                    DetailBottomBar(
                        onCopyAll = copyFullText,
                        onDeliver = { onDeliver(batchId) },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            containerColor = Color.Transparent,
        ) { padding ->
            val modifier = Modifier.fillMaxSize().padding(padding)
            when (val content = state.content) {
                DetailContent.Loading -> Column(
                    modifier = modifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    Text(
                        stringResource(R.string.detail_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DetailContent.Missing -> Box(modifier, contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.detail_missing),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is DetailContent.Chat -> ChatList(
                    content = content,
                    onOpenImage = { viewingPath = it.path },
                    onOpenFile = openFile,
                    onOpenUrl = openUrl,
                    modifier = modifier,
                )
                is DetailContent.PlainText -> PlainTextContent(content.text, openUrl, modifier)
                is DetailContent.Link -> LinkContent(content, openUrl, openFile, modifier)
                is DetailContent.Files -> FilesContent(content, openFile, modifier)
            }
        }
    }

    viewingPath?.let { path -> ImageViewerDialog(File(path), onDismiss = { viewingPath = null }) }
}

@Composable
private fun DetailBottomBar(
    onCopyAll: () -> Unit,
    onDeliver: () -> Unit,
) {
    val copyInteraction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BridgeGlassSurface(
            shape = CircleShape,
            shadowElevation = 10.dp,
            modifier = Modifier
                .weight(1f)
                .height(50.dp)
                .pressScale(copyInteraction, targetScale = 0.97f)
                .clickable(
                    interactionSource = copyInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onCopyAll,
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.detail_action_copy_all),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        BridgePrimaryCapsuleButton(
            text = stringResource(R.string.detail_action_deliver_batch),
            icon = Icons.AutoMirrored.Filled.Send,
            onClick = onDeliver,
            height = 50.dp,
            modifier = Modifier.weight(1.35f),
        )
    }
}

@Composable
private fun detailSubtitle(source: String?, content: DetailContent): String? {
    val meta = when (content) {
        DetailContent.Loading, DetailContent.Missing -> return null
        is DetailContent.Chat -> stringResource(R.string.detail_meta_messages, content.messageCount)
        is DetailContent.PlainText -> stringResource(R.string.detail_meta_chars, content.text.length)
        is DetailContent.Link -> content.source?.takeIf { it.isNotBlank() } ?: stringResource(R.string.detail_meta_link)
        is DetailContent.Files -> stringResource(R.string.detail_meta_files, content.files.size)
    }
    val cleanSource = source?.takeIf { it.isNotBlank() }
    return if (cleanSource != null && content !is DetailContent.Link) "$cleanSource · $meta" else meta
}

private fun extractPlainText(content: DetailContent): String? = when (content) {
    DetailContent.Loading, DetailContent.Missing -> null
    is DetailContent.PlainText -> content.text
    is DetailContent.Link -> buildList {
        content.title?.takeIf { it.isNotBlank() }?.let(::add)
        content.url?.takeIf { it.isNotBlank() }?.let(::add)
        content.text?.takeIf { it.isNotBlank() }?.let(::add)
    }.joinToString("\n\n").ifBlank { null }
    is DetailContent.Files -> content.files.joinToString("\n") { it.name }.ifBlank { null }
    is DetailContent.Chat -> {
        val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        val dateFmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        val lines = mutableListOf<String>()
        for (item in content.items) {
            when (item) {
                is ChatItem.DateDivider -> lines += "— ${dateFmt.format(item.date)} —"
                is ChatItem.Message -> {
                    val body = item.tokens.joinToString("\n") { token ->
                        when (token) {
                            is BubbleToken.Text -> token.text
                            is BubbleToken.Image -> "[图片: ${token.name}]"
                            is BubbleToken.Video -> "[视频: ${token.name}]"
                            is BubbleToken.Attachment -> "[文件: ${token.name}]"
                            is BubbleToken.Link -> "${token.title} ${token.url}"
                            is BubbleToken.Channels -> "${token.title} ${token.url}"
                        }
                    }
                    lines += "${item.sender} (${timeFmt.format(item.time)}):\n$body"
                }
            }
        }
        lines.joinToString("\n\n").ifBlank { null }
    }
}

private const val CLIP_LABEL_DETAIL = "WeChatBridge detail"

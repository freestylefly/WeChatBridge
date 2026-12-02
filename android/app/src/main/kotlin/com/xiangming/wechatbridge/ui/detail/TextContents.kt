package com.xiangming.wechatbridge.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.util.ByteFormat
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.KindLinkColor
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import java.io.File

/** 正文里的 http(s) 链接可点；非 http(s) 的不加链接。 */
internal fun linkified(text: String, linkColor: Color, onOpenUrl: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        append(text)
        for (range in DetailLinks.linkRanges(text)) {
            val url = text.substring(range.first, range.last + 1)
            addLink(
                LinkAnnotation.Clickable(
                    tag = url,
                    styles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = { onOpenUrl(url) },
                ),
                range.first,
                range.last + 1,
            )
        }
    }

/** 不是聊天记录格式的文字：全文按行分块放进 LazyColumn（长文也不会一次性排版）。 */
@Composable
internal fun PlainTextContent(text: String, onOpenUrl: (String) -> Unit, modifier: Modifier = Modifier) {
    val chunks = remember(text) { text.split("\n").chunked(LINES_PER_CHUNK).map { it.joinToString("\n") } }
    val linkColor = MaterialTheme.colorScheme.primary
    val appColors = LocalAppColors.current
    val elevation = if (appColors.isDark) 0.dp else 1.5.dp

    SelectionContainer(modifier) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(chunks.size, key = { it }) { index ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = elevation,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (index == 0) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(KindNoteColor.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = AppIcons.NoteDocument,
                                    contentDescription = null,
                                    tint = KindNoteColor,
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                        Text(
                            linkified(chunks[index], linkColor, onOpenUrl),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                        )
                    }
                }
            }
        }
    }
}

/** 分享进来的链接 / 文字：标题、可点链接、全文、来源，以及随附文件。 */
@Composable
internal fun LinkContent(
    content: DetailContent.Link,
    onOpenUrl: (String) -> Unit,
    onOpenFile: (File, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val linkColor = MaterialTheme.colorScheme.primary
    val appColors = LocalAppColors.current
    val elevation = if (appColors.isDark) 0.dp else 1.5.dp

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (content.title != null || content.url != null || content.source != null) {
            item(key = "link-header") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = elevation,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(KindLinkColor.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = AppIcons.LinkChain,
                                contentDescription = null,
                                tint = KindLinkColor,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                content.title?.let {
                                    Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                }
                                content.url?.let { url ->
                                    Text(linkified(url, linkColor, onOpenUrl), style = MaterialTheme.typography.bodyMedium)
                                }
                                content.source?.let { source ->
                                    Text(
                                        stringResource(R.string.detail_from, source),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = appColors.onSurfaceMuted,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        content.text?.let { text ->
            val chunks = text.split("\n").chunked(LINES_PER_CHUNK).map { it.joinToString("\n") }
            items(chunks.size, key = { "t$it" }) { index ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = elevation,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            linkified(chunks[index], linkColor, onOpenUrl),
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }
        }
        if (content.files.isNotEmpty()) fileItems(content.files, onOpenFile)
    }
}

/** 纯文件批次：列出文件，点一下交给系统打开。 */
@Composable
internal fun FilesContent(
    content: DetailContent.Files,
    onOpenFile: (File, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content.error?.let { error ->
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(R.string.detail_read_failed, error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }
        fileItems(content.files, onOpenFile)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.fileItems(
    files: List<DetailFile>,
    onOpenFile: (File, String) -> Unit,
) {
    item(key = "files-header") {
        Text(
            stringResource(R.string.detail_files_section),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, start = 4.dp),
        )
    }
    items(files.size, key = { "f$it" }) { index ->
        val file = files[index]
        AttachmentCard(
            kind = AttachmentKind.FILE,
            title = file.name,
            subtitle = ByteFormat.string(file.byteCount),
            onClick = { onOpenFile(file.file, file.name) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private const val LINES_PER_CHUNK = 40

package com.xiangming.wechatbridge.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.KindChatColor
import com.xiangming.wechatbridge.ui.theme.KindFileColor
import com.xiangming.wechatbridge.ui.theme.KindLinkColor
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** 气泡式聊天列表。LazyColumn 只组合可见的行，1000 条也不卡；每行的切分与文件查找都在加载时做完。 */
@Composable
internal fun ChatList(
    content: DetailContent.Chat,
    onOpenImage: (File) -> Unit,
    onOpenFile: (File, String) -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateFormatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL) }
    val timeFormatter = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(content.items, key = { it.key }, contentType = { it::class }) { item ->
            when (item) {
                is ChatItem.DateDivider -> DateCapsule(text = dateFormatter.format(item.date))
                is ChatItem.Message -> MessageRow(
                    item = item,
                    timeText = timeFormatter.format(item.time),
                    onOpenImage = onOpenImage,
                    onOpenFile = onOpenFile,
                    onOpenUrl = onOpenUrl,
                )
            }
        }
    }
}

@Composable
private fun DateCapsule(text: String) {
    val appColors = LocalAppColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = appColors.surfaceSub,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = appColors.onSurfaceMuted,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun MessageRow(
    item: ChatItem.Message,
    timeText: String,
    onOpenImage: (File) -> Unit,
    onOpenFile: (File, String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val appColors = LocalAppColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(item.sender, modifier = Modifier.alpha(if (item.showsSender) 1f else 0f))
        Column(
            verticalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.weight(1f, fill = false),
        ) {
            if (item.showsSender) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.sender,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = senderColor(item.sender),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = appColors.onSurfaceMuted,
                    )
                }
            }
            item.tokens.forEachIndexed { idx, token ->
                TokenView(
                    token = token,
                    isLeadBubble = item.showsSender && idx == 0,
                    onOpenImage = onOpenImage,
                    onOpenFile = onOpenFile,
                    onOpenUrl = onOpenUrl,
                )
            }
        }
        Spacer(Modifier.width(18.dp))
    }
}

@Composable
private fun Avatar(name: String, modifier: Modifier = Modifier) {
    val bg = senderColor(name)
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            avatarInitial(name),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

/** 跳过微信昵称常见的前导点号/空白/标点，提取更有辨识度的首字。 */
private fun avatarInitial(name: String): String {
    val trimmed = name.trim()
    val candidate = trimmed.dropWhile { ch ->
        ch == '·' || ch == '.' || ch == '_' || ch == '-' || ch == '@' || ch.isWhitespace()
    }.ifEmpty { trimmed }
    val first = candidate.codePoints().findFirst()
    return if (first.isPresent) String(Character.toChars(first.asInt)).uppercase() else ""
}

/** 8 组低饱和莫兰迪色板：雾蓝、鼠尾草绿、暖杏、浅紫、珊瑚粉、青瓷、暖麦、岩灰蓝。 */
private val MorandiPalette = listOf(
    Color(0xFF5C82A6), // 雾蓝
    Color(0xFF5E947A), // 鼠尾草绿
    Color(0xFFC98C5E), // 暖杏
    Color(0xFF8574A8), // 浅紫
    Color(0xFFC4717A), // 珊瑚粉
    Color(0xFF55949C), // 青瓷蓝
    Color(0xFFB5924C), // 暖麦金
    Color(0xFF6B7A8F), // 岩灰蓝
)

/** 同一个名字永远分配同一个低饱和莫兰迪色（稳定 djb2 哈希，头像与发送人名称同色）。 */
internal fun senderColor(name: String): Color {
    var seed = 5381L
    name.codePoints().forEach { seed = (seed * 33 + it) and 0xFFFFFFFFL }
    return MorandiPalette[(seed % MorandiPalette.size).toInt()]
}

private val DarkBubbleSurface = Color(0xFF22262B)

@Composable
private fun TokenView(
    token: BubbleToken,
    isLeadBubble: Boolean,
    onOpenImage: (File) -> Unit,
    onOpenFile: (File, String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val appColors = LocalAppColors.current
    val bubbleColor = if (appColors.isDark) DarkBubbleSurface else MaterialTheme.colorScheme.surface
    val bubbleElevation = if (appColors.isDark) 0.dp else 1.5.dp

    when (token) {
        is BubbleToken.Text -> {
            val bubbleShape = RoundedCornerShape(
                topStart = if (isLeadBubble) 4.dp else 14.dp,
                topEnd = 14.dp,
                bottomEnd = 14.dp,
                bottomStart = 14.dp,
            )
            Surface(
                shape = bubbleShape,
                color = bubbleColor,
                shadowElevation = bubbleElevation,
            ) {
                SelectionContainer {
                    Text(
                        token.text,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 21.sp),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        is BubbleToken.Image -> {
            val file = token.file
            if (file == null) {
                AttachmentCard(
                    kind = AttachmentKind.IMAGE,
                    title = token.name,
                    subtitle = stringResource(R.string.detail_image_missing),
                    onClick = null,
                )
            } else {
                ImageTile(token, file, onClick = { onOpenImage(file) })
            }
        }
        is BubbleToken.Video -> AttachmentCard(
            kind = AttachmentKind.VIDEO,
            title = token.name,
            subtitle = stringResource(R.string.detail_video),
            onClick = token.file?.let { file -> { onOpenFile(file, token.name) } },
        )
        is BubbleToken.Attachment -> AttachmentCard(
            kind = AttachmentKind.FILE,
            title = token.name,
            subtitle = stringResource(R.string.detail_file),
            onClick = token.file?.let { file -> { onOpenFile(file, token.name) } },
        )
        is BubbleToken.Link -> AttachmentCard(
            kind = AttachmentKind.LINK,
            title = token.title,
            subtitle = token.host,
            onClick = { onOpenUrl(token.url) },
        )
        is BubbleToken.Channels -> AttachmentCard(
            kind = AttachmentKind.CHANNELS,
            title = token.title,
            subtitle = stringResource(R.string.detail_channels),
            onClick = { onOpenUrl(token.url) },
        )
    }
}

@Composable
private fun ImageTile(token: BubbleToken.Image, file: File, onClick: () -> Unit) {
    val density = LocalDensity.current.density
    val (width, height) = displaySizeDp(token.widthPx, token.heightPx, density)
    val description = stringResource(R.string.detail_image_cd, token.name)
    val context = LocalContext.current
    val request = remember(file) {
        // 解码时按 600px 下采样：一份转发记录可能带几十张原图。
        ImageRequest.Builder(context).data(file).size(THUMBNAIL_PIXELS).build()
    }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .size(width.dp, height.dp)
            .clip(shape)
            .background(LocalAppColors.current.surfaceSub)
            .border(0.5.dp, LocalAppColors.current.subtleDivider, shape)
            .semantics { contentDescription = description }
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = request,
            contentDescription = null, // 外层 Box 已带同一描述，避免读两遍
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
    }
}

private const val THUMBNAIL_PIXELS = 600

internal enum class AttachmentKind {
    IMAGE,
    VIDEO,
    FILE,
    LINK,
    CHANNELS,
}

/** 视频 / 文件 / 链接 / 视频号 / 缺失图片 的精致纯白圆角卡片，使用 40dp 柔和色块底托 + 矢量图标。 */
@Composable
internal fun AttachmentCard(
    kind: AttachmentKind,
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val cardColor = if (appColors.isDark) DarkBubbleSurface else MaterialTheme.colorScheme.surface
    val elevation = if (appColors.isDark) 0.dp else 1.5.dp
    val shape = RoundedCornerShape(14.dp)

    val (icon, tint, containerColor) = when (kind) {
        AttachmentKind.IMAGE -> Triple(ImageFrameIcon, KindChatColor, KindChatColor.copy(alpha = 0.12f))
        AttachmentKind.VIDEO -> Triple(PlayCircleIcon, KindNoteColor, KindNoteColor.copy(alpha = 0.13f))
        AttachmentKind.FILE -> Triple(AppIcons.FileAttachment, KindFileColor, KindFileColor.copy(alpha = 0.12f))
        AttachmentKind.LINK -> Triple(AppIcons.LinkChain, KindLinkColor, KindLinkColor.copy(alpha = 0.12f))
        AttachmentKind.CHANNELS -> Triple(PlayCircleIcon, KindChatColor, KindChatColor.copy(alpha = 0.12f))
    }

    Surface(
        shape = shape,
        color = cardColor,
        shadowElevation = elevation,
        modifier = modifier
            .widthIn(max = 288.dp)
            .let { if (onClick != null) it.clip(shape).clickable(onClick = onClick) else it },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(containerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = appColors.onSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onClick != null) {
                Icon(
                    imageVector = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = appColors.onSurfaceMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** 精致圆润线框图片图标（用于未随附图片卡片）。 */
private val ImageFrameIcon: ImageVector by lazy {
    ImageVector.Builder("ImageFrame", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            addPathNodes("M5,3 H19 A2,2 0 0 1 21,5 V19 A2,2 0 0 1 19,21 H5 A2,2 0 0 1 3,19 V5 A2,2 0 0 1 5,3 Z"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .addPath(
            addPathNodes("M8.5,10 A1.5,1.5 0 1 0 8.5,7 A1.5,1.5 0 1 0 8.5,10 Z"),
            fill = SolidColor(Color.Black),
        )
        .addPath(
            addPathNodes("M21,15 L16,10 L5,21"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** 精致圆润线框播放图标（用于视频/视频号卡片）。 */
private val PlayCircleIcon: ImageVector by lazy {
    ImageVector.Builder("PlayCircle", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            addPathNodes("M12,22 A10,10 0 1 0 12,2 A10,10 0 1 0 12,22 Z"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
        )
        .addPath(
            addPathNodes("M10,8.5 L16,12 L10,15.5 Z"),
            fill = SolidColor(Color.Black),
        )
        .build()
}

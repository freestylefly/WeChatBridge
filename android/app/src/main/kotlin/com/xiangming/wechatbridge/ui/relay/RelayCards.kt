package com.xiangming.wechatbridge.ui.relay

import android.content.res.Resources
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.summary.ShareSource
import com.xiangming.wechatbridge.core.util.HistoryLabel
import com.xiangming.wechatbridge.core.util.HistoryStrings
import com.xiangming.wechatbridge.data.DeliveryStatus
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.BridgeBentoCard
import com.xiangming.wechatbridge.ui.theme.BridgePrimaryCapsuleButton
import com.xiangming.wechatbridge.ui.theme.KindChatColor
import com.xiangming.wechatbridge.ui.theme.KindFileColor
import com.xiangming.wechatbridge.ui.theme.KindLinkColor
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme
import com.xiangming.wechatbridge.ui.theme.pressScale
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** [HistoryLabel]'s copy and date formats, from string resources. */
class RelayHistoryStrings(private val resources: Resources) : HistoryStrings {
    override fun nameWithMore(firstName: String, count: Int) =
        resources.getString(R.string.relay_history_name_more, firstName, count)

    override fun today() = resources.getString(R.string.relay_history_today)
    override fun yesterday() = resources.getString(R.string.relay_history_yesterday)
    override fun todayAt(time: String) = resources.getString(R.string.relay_history_today_at, time)
    override fun oneFile() = resources.getString(R.string.relay_history_one_file)
    override fun fileCount(count: Int) = resources.getString(R.string.relay_history_file_count, count)
    override fun sentTo(name: String) = resources.getString(R.string.relay_history_sent_to, name)

    override fun monthDay(date: LocalDate, includeYear: Boolean): String =
        if (includeYear) {
            resources.getString(R.string.relay_history_month_day_year, date.year, date.monthValue, date.dayOfMonth)
        } else {
            resources.getString(R.string.relay_history_month_day, date.monthValue, date.dayOfMonth)
        }

    override fun clockTime(time: LocalTime) =
        resources.getString(R.string.relay_history_clock, time.hour, time.minute)
}

/** Everything the cards need to turn a summary into text. */
internal class RelayCardText(
    private val resources: Resources,
    private val now: Instant,
    private val zone: ZoneId,
) {
    private val strings = RelayHistoryStrings(resources)

    /** `8 条消息 · 3 个附件`; a text reads `文本`, a link `链接` (iOS `RelayCardView.counts`). */
    fun counts(summary: RelaySummary): String = summary.counts.format(
        messageFormat = { resources.getString(R.string.relay_count_messages, it) },
        textLabel = resources.getString(R.string.relay_kind_text),
        linkLabel = resources.getString(R.string.relay_kind_link),
        mediaFormat = { resources.getString(R.string.relay_count_attachments, it) },
    )

    /** `来源 · 8 条消息 · 3 个附件`: where it came from leads, as on iOS. */
    fun sourceLine(summary: RelaySummary): String =
        listOf(summary.source, counts(summary)).filter { it.isNotEmpty() }.joinToString(" · ")

    /** 精简单行元数据：`微信 · 29 条 · 5月26日` 或 `文件 · 2 个附件 · 今天 14:20`。 */
    fun metaLine(entry: RelayEntry, summary: RelaySummary): String {
        val countPart = when {
            summary.messageCount != null ->
                resources.getString(R.string.relay_count_messages_short, summary.messageCount)
            summary.kind == RelaySummary.Kind.TEXT -> resources.getString(R.string.relay_kind_text)
            summary.kind == RelaySummary.Kind.LINK -> resources.getString(R.string.relay_kind_link)
            summary.mediaCount > 0 ->
                resources.getString(R.string.relay_count_attachments, summary.mediaCount)
            else -> ""
        }
        return listOf(summary.source, countPart, shortTime(entry))
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
    }

    /** 精简短时间：`今天 14:20` / `昨天` / `5月26日`。 */
    fun shortTime(entry: RelayEntry): String {
        val instant = entry.summary?.start ?: entry.batch.createdAt
        return HistoryLabel.timestamp(instant, now, namesToday = true, strings = strings, zone = zone)
    }

    /** The chat's own time range when known, else when the batch arrived. */
    fun time(entry: RelayEntry): String {
        val summary = entry.summary
        val start = summary?.start
        if (start != null) return range(start, summary.end)
        val received = HistoryLabel.timestamp(entry.batch.createdAt, now, namesToday = true, strings = strings, zone = zone)
        return resources.getString(R.string.relay_received_at, received)
    }

    /** `10月20日 09:00–09:07`; both ends dated when the range crosses a day. */
    fun range(start: Instant, end: Instant?): String {
        val head = HistoryLabel.timestamp(start, now, namesToday = false, strings = strings, zone = zone)
        if (end == null || end == start) return head
        val sameDay = start.atZone(zone).toLocalDate() == end.atZone(zone).toLocalDate()
        val tail = if (sameDay) {
            HistoryLabel.clockTime(end, strings, zone)
        } else {
            HistoryLabel.timestamp(end, now, namesToday = false, strings = strings, zone = zone)
        }
        return "$head–$tail"
    }

    fun title(entry: RelayEntry): String =
        entry.summary?.title ?: entry.batch.items.firstOrNull()?.displayName
            ?: resources.getString(R.string.relay_untitled)

    fun status(entry: RelayEntry): CardStatus? {
        val summary = entry.summary
        if (entry.isCollecting) return CardStatus(resources.getString(R.string.relay_status_collecting), StatusTone.Collecting)
        // A WeChat export that failed to parse lands as plain files; a lone photo is not a failure.
        if (summary?.parseFailed == true && entry.batch.items.any { it.displayName.endsWith(".zip", ignoreCase = true) }) {
            return CardStatus(resources.getString(R.string.relay_status_parse_failed), StatusTone.Warning)
        }
        val target = entry.batch.targetName
        return when (entry.delivery) {
            DeliveryStatus.PENDING -> null // the normal state needs no tag
            DeliveryStatus.DELIVERED -> CardStatus(
                if (target.isNullOrEmpty()) {
                    resources.getString(R.string.relay_status_delivered)
                } else {
                    resources.getString(R.string.relay_status_delivered_to, target)
                },
                StatusTone.Quiet,
            )
            DeliveryStatus.COPIED -> CardStatus(resources.getString(R.string.relay_status_copied), StatusTone.Quiet)
            DeliveryStatus.FAILED -> CardStatus(resources.getString(R.string.relay_status_failed), StatusTone.Warning)
            DeliveryStatus.EXPIRED -> CardStatus(resources.getString(R.string.relay_status_expired), StatusTone.Quiet)
        }
    }

    companion object {
        /** A text's lines as written, except that a bare link shows only its domain and at most one link is shown. */
        fun previewLines(summary: RelaySummary): List<String> {
            if (summary.kind != RelaySummary.Kind.TEXT) return summary.preview
            var sawLink = false
            return summary.preview.mapNotNull { line ->
                val host = linkHost(line.trim()) ?: return@mapNotNull line
                if (sawLink) {
                    null
                } else {
                    sawLink = true
                    host
                }
            }
        }

        private fun linkHost(text: String): String? {
            val isLink = text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)
            if (!isLink || text.any { it.isWhitespace() }) return null
            return ShareSource.displayHost(text)
        }
    }
}

internal enum class StatusTone { Collecting, Quiet, Warning }

internal data class CardStatus(val text: String, val tone: StatusTone)

private val CardCornerRadius = 20.dp
private val CardShape = RoundedCornerShape(CardCornerRadius)

/** One batch. Taps open it (or toggle it while selecting); a long press starts selecting. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RelayCard(
    entry: RelayEntry,
    text: RelayCardText,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDeliverSingle: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val selectLabel = stringResource(R.string.a11y_relay_card_select)
    val interactionSource = remember { MutableInteractionSource() }

    BridgeBentoCard(
        modifier = modifier
            .fillMaxWidth()
            // 多选时卡片整体就是一个勾选项：读屏要能读出「已选中」。
            .semantics { if (selecting) this.selected = selected }
            .pressScale(interactionSource, targetScale = 0.985f),
        cornerRadius = CardCornerRadius,
        highlighted = selected,
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CardShape)
                .then(
                    if (selected) {
                        Modifier.border(1.5.dp, colors.primary, CardShape)
                    } else {
                        Modifier
                    },
                )
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                    onLongClickLabel = selectLabel,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                ),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                if (selecting) {
                    // The whole card toggles; the box is only the indicator.
                    Checkbox(
                        checked = selected,
                        onCheckedChange = null,
                        modifier = Modifier.padding(top = 9.dp),
                    )
                }
                KindBadge(entry.summary?.kind)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = text.title(entry),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.5.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        text.status(entry)?.let { StatusTag(it) }
                    }

                    val summary = entry.summary
                    if (summary == null) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(top = 4.dp).size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        val lines = remember(summary) {
                            RelayCardText.previewLines(summary)
                                .filter { it.isNotBlank() }
                                .take(2)
                        }
                        if (lines.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                for (line in lines) {
                                    PreviewLine(line)
                                }
                            }
                        }

                        if (summary.mediaCount > 0 && summary.messageCount != null) {
                            MediaCountBadge(count = summary.mediaCount)
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = text.metaLine(entry, summary),
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                color = appColors.onSurfaceMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (!selecting) {
                                Spacer(Modifier.width(8.dp))
                                QuickDeliverPill(onClick = onDeliverSingle)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaCountBadge(count: Int) {
    val appColors = LocalAppColors.current
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(appColors.surfaceSub)
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = AppIcons.FileAttachment,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = stringResource(R.string.relay_media_badge, count),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuickDeliverPill(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .pressScale(interactionSource, targetScale = 0.94f)
            .clip(CircleShape)
            .background(appColors.surfaceTint)
            .border(0.75.dp, appColors.surfaceTintBorder, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 5.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = stringResource(R.string.relay_quick_deliver),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.primary,
            maxLines = 1,
        )
        Icon(
            imageVector = AppIcons.ArrowRight,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(13.dp),
        )
    }
}

@Composable
private fun PreviewLine(line: String) {
    Text(
        text = line,
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 13.sp,
            lineHeight = 19.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Which kind of content a card holds, at a glance: 42dp 柔和渐变色块底托 + 矢量图标。 */
@Composable
private fun KindBadge(kind: RelaySummary.Kind?) {
    val (icon: ImageVector, tint: Color, description: Int) = when (kind) {
        RelaySummary.Kind.CHAT -> Triple(AppIcons.ChatBubble, KindChatColor, R.string.relay_kind_chat_desc)
        RelaySummary.Kind.LINK -> Triple(AppIcons.LinkChain, KindLinkColor, R.string.relay_kind_link_desc)
        RelaySummary.Kind.TEXT -> Triple(AppIcons.NoteDocument, KindNoteColor, R.string.relay_kind_text_desc)
        RelaySummary.Kind.FILES, null -> Triple(AppIcons.FileAttachment, KindFileColor, R.string.relay_kind_files_desc)
    }
    val label = stringResource(description)
    val badgeShape = RoundedCornerShape(13.dp)
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(badgeShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(tint.copy(alpha = 0.16f), tint.copy(alpha = 0.07f)),
                ),
            )
            .border(0.5.dp, tint.copy(alpha = 0.18f), badgeShape)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun StatusTag(status: CardStatus) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    when (status.tone) {
        StatusTone.Collecting -> {
            // 降噪后的微灰淡青细小角标，避免多条记录同为收集中时满屏抢戏
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(appColors.surfaceSub)
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = 0.7f)),
                )
                Text(
                    text = status.text,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        StatusTone.Quiet -> {
            Text(
                text = status.text,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = appColors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(appColors.surfaceSub)
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            )
        }
        StatusTone.Warning -> {
            Text(
                text = status.text,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = colors.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.error.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            )
        }
    }
}

/** An open collection: its own card above the batches, with a way to finish it. */
@Composable
internal fun CollectionCard(
    model: CollectionCardModel,
    text: RelayCardText,
    enabled: Boolean,
    onOpen: () -> Unit,
    onDeliver: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    val name = model.collection.name.ifEmpty { stringResource(R.string.relay_collection_untitled) }
    val summary = stringResource(
        R.string.relay_collection_summary_compact,
        model.batchIds.size,
        model.messageCount,
    )

    val openInteraction = remember { MutableInteractionSource() }

    BridgeBentoCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 22.dp,
        highlighted = true,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PinnedBadge()
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CollectingPill()
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .alpha(if (enabled) 1f else 0.45f)
                        .pressScale(openInteraction, targetScale = 0.97f)
                        .clip(CircleShape)
                        .background(appColors.primarySoft)
                        .border(0.9.dp, appColors.surfaceTintBorder, CircleShape)
                        .clickable(
                            enabled = enabled,
                            interactionSource = openInteraction,
                            indication = LocalIndication.current,
                            role = Role.Button,
                            onClick = onOpen,
                        )
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.relay_collection_open),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BridgePrimaryCapsuleButton(
                    text = stringResource(R.string.relay_collection_deliver),
                    onClick = onDeliver,
                    enabled = enabled,
                    height = 40.dp,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 置顶收集卡标题前的「置顶」小胶囊。 */
@Composable
private fun PinnedBadge() {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    Text(
        text = "置顶",
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        color = colors.primary,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(appColors.primarySoft)
            .border(0.6.dp, appColors.surfaceTintBorder, CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    )
}

/** 置顶收集卡右上角胶囊：内嵌 1.8s 呼吸绿点。 */
@Composable
private fun CollectingPill() {
    val colors = MaterialTheme.colorScheme
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(appColors.primarySoft)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        BreathingDot(color = colors.primary)
        Text(
            text = stringResource(R.string.relay_status_collecting),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = colors.primary,
            maxLines = 1,
        )
    }
}

/** 1.8s 极缓呼吸动效状态点（Robolectric 环境下静态展示，避免虚拟时钟卡顿）。 */
@Composable
private fun BreathingDot(color: Color) {
    val isRobolectric = remember { Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    val pulse = if (isRobolectric) {
        0.5f
    } else {
        val transition = rememberInfiniteTransition(label = "collectingBreath")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "breathPulse",
        )
        animated
    }
    Box(
        modifier = Modifier.size(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .scale(0.75f + 0.3f * pulse)
                .alpha(0.18f + 0.16f * pulse)
                .clip(CircleShape)
                .background(color),
        )
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

// region Previews

internal fun previewEntry(
    summary: RelaySummary?,
    targetName: String? = null,
    delivered: Boolean = false,
    collecting: Boolean = false,
    itemNames: List<String> = listOf("聊天记录.zip"),
): RelayEntry {
    val id = UUID.randomUUID()
    val created = Instant.parse("2026-11-24T08:30:00Z")
    val items = itemNames.map { name ->
        ReadyItem(UUID.randomUUID(), id, name, File(name), 1_024, null, created, ShareAction.CLAUDE)
    }
    val outcome = if (delivered) {
        com.xiangming.wechatbridge.core.inbox.BatchOutcome(
            kind = com.xiangming.wechatbridge.core.inbox.BatchOutcome.Kind.DELIVERED,
            at = created,
        )
    } else {
        null
    }
    val batch = ReadyBatch(id, File("."), created, ShareAction.CLAUDE, items, outcome, targetName, isFirstSeen = false)
    return RelayEntry(batch, summary, collecting)
}

internal val previewChat = RelaySummary(
    title = "产品讨论群",
    messageCount = 86,
    senders = listOf("小明", "小红"),
    start = Instant.parse("2026-11-24T01:00:00Z"),
    end = Instant.parse("2026-11-24T02:07:00Z"),
    preview = listOf("小明：周五前把方案定下来", "小红：好的，我今晚补上数据"),
    mediaCount = 3,
    kind = RelaySummary.Kind.CHAT,
    source = ShareSource.WECHAT,
    last = RelaySummary.Last("小明", Instant.parse("2026-11-24T02:07:00Z"), "收到，谢谢大家"),
)

internal val previewLink = RelaySummary(
    title = "分享的链接",
    preview = listOf("https://github.com/example/project/issues/1"),
    kind = RelaySummary.Kind.TEXT,
    source = ShareSource.WEB,
)

internal val previewFiles = RelaySummary(
    title = "2 个文件",
    preview = listOf("报告.pdf", "截图.png"),
    mediaCount = 2,
    kind = RelaySummary.Kind.FILES,
    source = ShareSource.FILES,
)

@Composable
private fun PreviewCard(entry: RelayEntry, selecting: Boolean = false, selected: Boolean = false) {
    val resources = LocalContext.current.resources
    val text = remember { RelayCardText(resources, Instant.parse("2026-11-24T10:00:00Z"), ZoneId.of("Asia/Shanghai")) }
    RelayCard(
        entry = entry,
        text = text,
        selecting = selecting,
        selected = selected,
        onClick = {},
        onLongClick = {},
        onDeliverSingle = {},
        modifier = Modifier.padding(8.dp),
    )
}

@Preview(name = "聊天记录卡", showBackground = true)
@Composable
private fun ChatCardPreview() = WeChatBridgeTheme {
    PreviewCard(previewEntry(previewChat, targetName = "Claude", delivered = true))
}

@Preview(name = "文本/链接卡", showBackground = true)
@Composable
private fun LinkCardPreview() = WeChatBridgeTheme {
    PreviewCard(previewEntry(previewLink, itemNames = listOf("分享的链接.txt")))
}

@Preview(name = "纯文件卡（选中）", showBackground = true)
@Composable
private fun FilesCardPreview() = WeChatBridgeTheme {
    PreviewCard(previewEntry(previewFiles, itemNames = listOf("报告.pdf", "截图.png")), selecting = true, selected = true)
}

@Preview(name = "收集卡", showBackground = true)
@Composable
private fun CollectionCardPreview() = WeChatBridgeTheme {
    val resources = LocalContext.current.resources
    val text = remember { RelayCardText(resources, Instant.parse("2026-11-24T10:00:00Z"), ZoneId.of("Asia/Shanghai")) }
    CollectionCard(
        model = CollectionCardModel(
            collection = BatchCollection(name = "周会记录"),
            batchIds = listOf(UUID.randomUUID(), UUID.randomUUID()),
            messageCount = 180,
            lastStart = previewChat.start,
            lastEnd = previewChat.end,
        ),
        text = text,
        enabled = true,
        onOpen = {},
        onDeliver = {},
        modifier = Modifier.padding(8.dp),
    )
}

// endregion

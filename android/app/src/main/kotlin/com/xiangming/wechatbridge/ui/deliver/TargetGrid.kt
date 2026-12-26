package com.xiangming.wechatbridge.ui.deliver

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.deliver.TargetOption
import com.xiangming.wechatbridge.ui.theme.AppMotion
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

private const val GRID_COLUMNS = 4
private val IconSize = 44.dp
private val IconShape = RoundedCornerShape(12.dp)
private val RingShape = RoundedCornerShape(15.dp)
private val TileShape = RoundedCornerShape(14.dp)

/**
 * 4 列目标宫格。顺序完全取自 [targets]（面板打开时定下的顺序），发送后不会重排。
 * 未安装的目标轻度置灰；点它不会选中，只回调 [onUnavailable] 让外面给提示。
 */
@Composable
internal fun TargetGrid(
    targets: List<TargetOption>,
    selectedId: String?,
    onSelect: (TargetOption) -> Unit,
    onUnavailable: (TargetOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        targets.chunked(GRID_COLUMNS).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                row.forEach { option ->
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        TargetTile(
                            option = option,
                            selected = option.id == selectedId,
                            onClick = {
                                if (option.isInstalled) {
                                    if (option.id != selectedId) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    onSelect(option)
                                } else {
                                    onUnavailable(option)
                                }
                            },
                        )
                    }
                }
                repeat(GRID_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun TargetTile(
    option: TargetOption,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val installed = option.isInstalled
    val selectedLabel = stringResource(R.string.deliver_target_selected)
    val notInstalledLabel = stringResource(R.string.deliver_target_not_installed_badge)
    val interactionSource = remember { MutableInteractionSource() }

    val tileBackground by animateColorAsState(
        targetValue = if (selected) appColors.surfaceTint else Color.Transparent,
        animationSpec = tween(180),
        label = "tileBackground",
    )
    val ringColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = tween(180),
        label = "ringColor",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.04f else 1f,
        animationSpec = AppMotion.playfulSpring(),
        label = "iconScale",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interactionSource, targetScale = 0.94f)
            .clip(TileShape)
            .background(tileBackground)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                this.selected = selected
                contentDescription = buildString {
                    append(option.name)
                    if (selected) append(", ").append(selectedLabel)
                    if (!installed) append(", ").append(notInstalledLabel)
                }
            }
            .alpha(if (installed) 1f else 0.45f)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    }
                    .border(width = 2.dp, color = ringColor, shape = RingShape)
                    .padding(3.dp),
            ) {
                TargetIcon(option = option, installed = installed)
            }

            // 右上角微信绿勾角标：弹簧弹出
            androidx.compose.animation.AnimatedVisibility(
                visible = selected,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 3.dp, y = (-3).dp),
                enter = scaleIn(
                    animationSpec = AppMotion.playfulSpring(),
                    initialScale = 0.25f,
                ) + fadeIn(tween(120)),
                exit = scaleOut(
                    animationSpec = AppMotion.snappySpring(),
                    targetScale = 0.25f,
                ) + fadeOut(tween(100)),
            ) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(1.5.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(11.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }

        Text(
            text = option.name,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )

        if (!installed) {
            Text(
                text = notInstalledLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp),
                color = appColors.onSurfaceMuted,
                maxLines = 1,
            )
        }
    }
}

/**
 * 三层目标图标策略，统一 44dp、12dp 圆角、0.5dp 极淡描边：
 * 1. 内置高清官方 PNG；
 * 2. 已安装且无内置 PNG 的 App -> PackageManager 真实应用图标；
 * 3. 文件夹 / 其他应用用干净矢量图标；其余未安装项用克制的圆角首字徽章兜底。
 */
@Composable
private fun TargetIcon(option: TargetOption, installed: Boolean) {
    val appColors = LocalAppColors.current
    val strokeColor = if (appColors.isDark) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color(0x140F172A)
    }
    val desaturate = remember {
        ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    }
    val logoRes = logoResource(option.profile.logo)
    val isSpecialSystemTarget = option.profile.kind == TargetKind.FOLDER || option.profile.kind == TargetKind.CHOOSER
    val appBitmap = if (logoRes == null && !isSpecialSystemTarget) {
        rememberAppIcon(
            packageNames = option.profile.packageNames,
            enabled = installed && option.profile.packageNames.isNotEmpty(),
        )
    } else {
        null
    }

    val containerModifier = Modifier
        .size(IconSize)
        .clip(IconShape)
        .border(width = 0.5.dp, color = strokeColor, shape = IconShape)

    when {
        // ① 内置高清官方 PNG
        logoRes != null -> {
            Image(
                painter = painterResource(logoRes),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = containerModifier,
                colorFilter = if (installed) null else desaturate,
            )
        }
        // ② 手机已安装应用的真实系统图标
        appBitmap != null -> {
            Image(
                bitmap = appBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = containerModifier,
                colorFilter = if (installed) null else desaturate,
            )
        }
        // ③-a 文件夹：干净矢量图标
        option.profile.kind == TargetKind.FOLDER -> {
            Box(
                modifier = containerModifier.background(appColors.surfaceSub),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = FolderIcon,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = KindNoteColor,
                )
            }
        }
        // ③-b 其他应用：干净矢量图标
        option.profile.kind == TargetKind.CHOOSER -> {
            Box(
                modifier = containerModifier.background(appColors.surfaceSub),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = OtherAppIcon,
                    contentDescription = null,
                    modifier = Modifier.size(21.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // ③-c 未安装或加载兜底：克制的圆角首字徽章
        else -> {
            val style = monogramStyle(option.id, appColors.isDark)
            val bg = if (installed) style.background else appColors.surfaceSub
            val fg = if (installed) style.foreground else appColors.onSurfaceMuted
            Box(
                modifier = containerModifier.background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = monogramChar(option.name),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

package com.xiangming.wechatbridge.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Multi-layered emerald & jade ambient backdrop matching iOS 2.0 Liquid Glass.
 * Gives floating glass pills, top controls, and the floating bottom dock soft emerald
 * light to sit over instead of flat grey-white.
 */
@Composable
fun BridgeAmbientBackdrop(
    modifier: Modifier = Modifier,
) {
    val appColors = LocalAppColors.current
    val base = MaterialTheme.colorScheme.background
    val primaryGlow = if (appColors.isDark) WeChatGreenLight.copy(alpha = 0.20f) else WeChatGreen.copy(alpha = 0.14f)
    val secondaryGlow = if (appColors.isDark) WeChatJadeLight.copy(alpha = 0.14f) else WeChatJade.copy(alpha = 0.09f)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(base)
            .drawBehind {
                val w = size.width
                val h = size.height
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryGlow, Color.Transparent),
                        center = Offset(w * 0.16f, h * 0.02f),
                        radius = w * 0.92f,
                    ),
                    radius = w * 0.92f,
                    center = Offset(w * 0.16f, h * 0.02f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(secondaryGlow, Color.Transparent),
                        center = Offset(w * 0.88f, h * 0.08f),
                        radius = w * 0.72f,
                    ),
                    radius = w * 0.72f,
                    center = Offset(w * 0.88f, h * 0.08f),
                )
            },
    )
}

/**
 * Floating Liquid Glass control surface for Android (floating TabBar, filter pill bar,
 * floating action bars, and receipt cards). Translucent glass fill + specular hairline border.
 */
@Composable
fun BridgeGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    tint: Color? = null,
    shadowElevation: Dp = 12.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val appColors = LocalAppColors.current
    val fillColor = when {
        tint != null -> tint.copy(alpha = if (appColors.isDark) 0.28f else 0.18f)
        appColors.isDark -> Color(0xF21A201E)
        else -> Color(0xF5FFFFFF)
    }
    val borderBrush = Brush.verticalGradient(
        colors = if (appColors.isDark) {
            listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.06f))
        } else {
            listOf(Color.White.copy(alpha = 0.95f), Color.Black.copy(alpha = 0.06f))
        },
    )

    Box(
        modifier = modifier
            .shadow(
                elevation = shadowElevation,
                shape = shape,
                ambientColor = Color.Black.copy(alpha = if (appColors.isDark) 0.45f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (appColors.isDark) 0.50f else 0.10f),
            )
            .clip(shape)
            .background(fillColor)
            .border(width = 0.9.dp, brush = borderBrush, shape = shape),
        content = content,
    )
}

/** Soft fade beneath a floating top bar so scrolling cards never meet a hard edge. */
@Composable
fun BridgeTopBarScrim(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val color = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(32.dp)
            .drawBehind {
                if (visible) {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                color,
                                color.copy(alpha = 0.82f),
                                Color.Transparent,
                            ),
                        ),
                    )
                }
            },
    )
}

/** Covers the gap below the floating dock, including the gesture/navigation bar area. */
@Composable
fun BridgeBottomBarScrim(
    modifier: Modifier = Modifier,
    height: Dp = 100.dp,
) {
    val color = MaterialTheme.colorScheme.background
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, color, color),
                        endY = size.height,
                    ),
                )
            },
    )
}

/**
 * Crisp opaque Bento card for content layers (never muddy glass on content).
 * When [highlighted] is true, adds a soft emerald wash and subtle brand-green border.
 */
@Composable
fun BridgeBentoCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    highlighted: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val appColors = LocalAppColors.current
    val shape = RoundedCornerShape(cornerRadius)
    val borderColor = if (highlighted) {
        appColors.surfaceTintBorder
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (appColors.isDark) 0.55f else 0.80f)
    }
    val interactionSource = remember { MutableInteractionSource() }
    val clickMod = if (onClick != null) {
        Modifier
            .pressScale(interactionSource, targetScale = 0.985f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .shadow(
                elevation = if (appColors.isDark) 0.dp else if (highlighted) 6.dp else 4.dp,
                shape = shape,
                ambientColor = (if (highlighted) WeChatGreen else Color.Black).copy(alpha = 0.08f),
                spotColor = (if (highlighted) WeChatGreen else Color.Black).copy(alpha = 0.06f),
            )
            .then(clickMod),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (highlighted) 1.dp else 0.75.dp, borderColor),
        tonalElevation = 0.dp,
    ) {
        Box {
            if (highlighted) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    appColors.surfaceTint.copy(alpha = if (appColors.isDark) 0.75f else 0.85f),
                                    Color.Transparent,
                                ),
                            ),
                        ),
                )
            }
            Column(
                modifier = Modifier.padding(contentPadding),
                content = content,
            )
        }
    }
}

/**
 * Primary brand-green capsule button with specular top highlight border and tactile spring scale.
 */
@Composable
fun BridgePrimaryCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = 50.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val gradient = Brush.verticalGradient(
        colors = listOf(MaterialTheme.colorScheme.primary, WeChatGreenDark),
    )
    val highlight = Brush.verticalGradient(
        colors = listOf(Color.White.copy(alpha = 0.40f), Color.White.copy(alpha = 0.04f)),
    )

    Box(
        modifier = modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .shadow(
                elevation = if (enabled) 10.dp else 0.dp,
                shape = CircleShape,
                ambientColor = WeChatGreen.copy(alpha = 0.30f),
                spotColor = WeChatGreen.copy(alpha = 0.35f),
            )
            .clip(CircleShape)
            .background(gradient)
            .border(0.8.dp, highlight, CircleShape)
            .pressScale(interactionSource, targetScale = 0.97f)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(7.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

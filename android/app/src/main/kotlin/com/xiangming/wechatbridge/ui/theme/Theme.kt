package com.xiangming.wechatbridge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = WeChatGreen,
    onPrimary = Color.White,
    primaryContainer = LightSurfaceTint,
    onPrimaryContainer = Color(0xFF00391A),
    secondary = WeChatGreenDark,
    onSecondary = Color.White,
    secondaryContainer = LightSurfaceTint,
    onSecondaryContainer = Color(0xFF00391A),
    tertiary = WeChatGreenDark,
    tertiaryContainer = LightSurfaceTint,
    onTertiaryContainer = Color(0xFF00391A),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceDim = Color(0xFFE2E6EC),
    surfaceBright = LightSurface,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = Color(0xFFFAFBFD),
    surfaceContainer = LightSurfaceSub,
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceContainerHighest = Color(0xFFE3E7EE),
    inverseSurface = Color(0xFF1E2227),
    inverseOnSurface = Color(0xFFF3F5F7),
    inversePrimary = WeChatGreenLight,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = ErrorRed,
)

private val DarkColors = darkColorScheme(
    primary = WeChatGreenLight,
    onPrimary = Color(0xFF00391A),
    primaryContainer = DarkSurfaceTint,
    onPrimaryContainer = Color(0xFFD5F5E3),
    secondary = WeChatGreen,
    onSecondary = Color(0xFF00391A),
    secondaryContainer = Color(0xFF1A3A28),
    onSecondaryContainer = Color(0xFFD5F5E3),
    tertiary = WeChatGreen,
    tertiaryContainer = Color(0xFF1A3A28),
    onTertiaryContainer = Color(0xFFD5F5E3),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceDim = DarkBackground,
    surfaceBright = Color(0xFF31363D),
    surfaceContainerLowest = Color(0xFF0A0C0E),
    surfaceContainerLow = Color(0xFF16191C),
    surfaceContainer = DarkSurface,
    surfaceContainerHigh = DarkSurfaceSub,
    surfaceContainerHighest = Color(0xFF2F343B),
    inverseSurface = DarkOnSurface,
    inverseOnSurface = Color(0xFF1B1E21),
    inversePrimary = WeChatGreenDark,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = ErrorRed,
)

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** 轻盈白卡微质感扩展色板（互补 Material3 ColorScheme）。 */
@Immutable
data class AppExtendedColors(
    val surfaceSub: Color,
    val surfaceTint: Color,
    val surfaceTintBorder: Color,
    val onSurfaceMuted: Color,
    val subtleDivider: Color,
    val primarySoft: Color,
    val isDark: Boolean,
)

private val LightExtended = AppExtendedColors(
    surfaceSub = LightSurfaceSub,
    surfaceTint = LightSurfaceTint,
    surfaceTintBorder = LightSurfaceTintBorder,
    onSurfaceMuted = LightOnSurfaceMuted,
    subtleDivider = LightSubtleDivider,
    primarySoft = Color(0x1F07C160),
    isDark = false,
)

private val DarkExtended = AppExtendedColors(
    surfaceSub = DarkSurfaceSub,
    surfaceTint = DarkSurfaceTint,
    surfaceTintBorder = DarkSurfaceTintBorder,
    onSurfaceMuted = DarkOnSurfaceMuted,
    subtleDivider = DarkSubtleDivider,
    primarySoft = Color(0x2925D366),
    isDark = true,
)

val LocalAppColors = staticCompositionLocalOf { LightExtended }

/** 微信绿主色的轻盈白卡 Material3 主题；跟随系统深色模式，不使用动态取色以保持品牌色。 */
@Composable
fun WeChatBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppColors provides if (darkTheme) DarkExtended else LightExtended) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}

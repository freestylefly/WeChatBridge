package com.xiangming.wechatbridge.ui.theme

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * 全站统一动效规范（Motion Tokens）：
 * 物理弹簧为主，克制轻快，避免浮夸拖沓。
 */
object AppMotion {
    const val TAB_FADE_MS = 120
    const val PAGE_SLIDE_MS = 250
    const val SHEET_SLIDE_MS = 260

    /** 按压回弹、角标弹出、开关反馈：利落跟手。 */
    fun <T> snappySpring() = spring<T>(
        dampingRatio = 0.85f,
        stiffness = Spring.StiffnessMedium,
    )

    /** 容器展开、布局重排：柔和有呼吸感。 */
    fun <T> smoothSpring() = spring<T>(
        dampingRatio = 0.88f,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 略带弹性 Q 弹反馈（目标选中角标、入球提示）。 */
    fun <T> playfulSpring() = spring<T>(
        dampingRatio = 0.68f,
        stiffness = Spring.StiffnessMedium,
    )

    fun contentSizeSpring() = spring<IntSize>(
        dampingRatio = 0.88f,
        stiffness = Spring.StiffnessMediumLow,
    )

    // --- Navigation Transitions ---

    val tabEnter: EnterTransition = fadeIn(tween(TAB_FADE_MS))
    val tabExit: ExitTransition = fadeOut(tween(TAB_FADE_MS))

    private val slideSpec = tween<IntOffset>(PAGE_SLIDE_MS, easing = FastOutSlowInEasing)
    private val fadeSpec = tween<Float>(PAGE_SLIDE_MS, easing = FastOutSlowInEasing)

    /** 进入二级页面：从右侧 22% 轻滑入 + 淡入。 */
    val pushEnter: EnterTransition =
        slideInHorizontally(slideSpec) { it / 4 } + fadeIn(fadeSpec)

    /** 旧页面退后：向左微移 8% 视差。 */
    val pushExit: ExitTransition =
        slideOutHorizontally(slideSpec) { -it / 12 } + fadeOut(tween(180))

    /** 返回时旧页面还原。 */
    val popEnter: EnterTransition =
        slideInHorizontally(slideSpec) { -it / 12 } + fadeIn(tween(200))

    /** 返回时当前页面轻滑出。 */
    val popExit: ExitTransition =
        slideOutHorizontally(slideSpec) { it / 4 } + fadeOut(tween(180))

    /** 投递面板：从底部轻弹浮现。 */
    val sheetEnter: EnterTransition =
        slideInVertically(tween(SHEET_SLIDE_MS, easing = FastOutSlowInEasing)) { it / 5 } +
            fadeIn(tween(200))

    val sheetExit: ExitTransition =
        slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { it / 5 } +
            fadeOut(tween(180))
}

/**
 * 旗舰级按压微缩放反馈：按下轻缩，松手弹簧回弹。
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    targetScale: Float = 0.975f,
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) targetScale else 1f,
        animationSpec = AppMotion.snappySpring(),
        label = "pressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

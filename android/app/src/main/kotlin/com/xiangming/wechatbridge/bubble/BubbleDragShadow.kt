package com.xiangming.wechatbridge.bubble

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Colours for the drag card, taken from the Compose theme by the panel. */
internal data class DragShadowStyle(val background: Int, val foreground: Int)

/**
 * The shadow under the finger while a batch is dragged out: a small rounded
 * card with the batch title (one line, ellipsized), not a picture of the row.
 */
internal class DragCardShadow(context: Context, title: String, private val colors: DragShadowStyle) : View.DragShadowBuilder() {
    private val metrics = context.resources.displayMetrics
    private fun dp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, metrics)

    private val paddingX = dp(14f)
    private val paddingY = dp(10f)
    private val radius = dp(12f)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colors.foreground
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, metrics)
    }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.background }
    private val text: String = TextUtils.ellipsize(title, textPaint, dp(MAX_TEXT_DP), TextUtils.TruncateAt.END).toString()
    private val width = (ceil(textPaint.measureText(text)) + paddingX * 2).roundToInt().coerceAtLeast(dp(48f).roundToInt())
    private val height = (textPaint.fontMetrics.let { it.descent - it.ascent } + paddingY * 2).roundToInt()

    override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
        outShadowSize.set(width, height)
        // The finger sits at the bottom edge of the card, so the card stays visible above it.
        outShadowTouchPoint.set(width / 2, (height - 1).coerceAtLeast(0))
    }

    override fun onDrawShadow(canvas: Canvas) {
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), radius, radius, backgroundPaint)
        val baseline = paddingY - textPaint.fontMetrics.ascent
        canvas.drawText(text, paddingX, baseline, textPaint)
    }

    private companion object {
        const val MAX_TEXT_DP = 220f
    }
}

package com.musicone

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import kotlin.math.max
import kotlin.math.min

/** 用 Span 画行内代码的紧凑圆角胶囊底色，保留 TextView 原生的自动换行和长按选词能力。 */
internal class AiInlineCodeSpan(private val ink: Int, private val background: Int, private val density: Float) :
    MetricAffectingSpan(), LineBackgroundSpan {
    override fun updateMeasureState(paint: TextPaint) {
        paint.typeface = Typeface.create("monospace", paint.typeface?.style ?: Typeface.NORMAL)
        paint.textSize *= .88f
    }

    override fun updateDrawState(paint: TextPaint) {
        updateMeasureState(paint)
        paint.color = ink
        paint.bgColor = 0
    }

    override fun drawBackground(
        canvas: Canvas,
        paint: Paint,
        left: Int,
        right: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        lineNumber: Int,
    ) {
        val styled = text as? Spanned ?: return
        val from = max(start, styled.getSpanStart(this))
        val to = min(end, styled.getSpanEnd(this))
        if (from >= to) return
        val measure = TextPaint(paint)
        val x = left + Layout.getDesiredWidth(text, start, from, measure)
        val width = Layout.getDesiredWidth(text, from, to, measure)
        if (width <= 0f) return

        // 用字体度量围绕基线贴合绘制，避免吃满整行行高导致上下行代码块粘连成方块。
        val fm = paint.fontMetrics
        val padY = 1.5f * density
        val padX = 2.5f * density
        val bgLeft = (x - padX).coerceAtLeast(left.toFloat())
        val bgRight = (x + width + padX).coerceAtMost(right.toFloat())
        val bgTop = (baseline + fm.ascent - padY).coerceAtLeast(top.toFloat())
        val bgBottom = (baseline + fm.descent + padY).coerceAtMost(bottom.toFloat())
        if (bgRight <= bgLeft || bgBottom <= bgTop) return

        val radius = 6f * density
        val oldColor = paint.color
        val oldStyle = paint.style
        val oldAntiAlias = paint.isAntiAlias
        paint.color = background
        paint.style = Paint.Style.FILL
        paint.isAntiAlias = true
        canvas.drawRoundRect(bgLeft, bgTop, bgRight, bgBottom, radius, radius, paint)
        paint.color = oldColor
        paint.style = oldStyle
        paint.isAntiAlias = oldAntiAlias
    }
}

package com.musicone

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.MetricAffectingSpan
import kotlin.math.max
import kotlin.math.min

/** 行内代码底色在文字左右各留的宽度；正文控件两侧要让出同样的绘制空间，见 [AiMarkdown]。 */
internal const val AI_INLINE_CODE_PAD_X_DP = 2.5f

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
        val x = left + leadingMargin(styled, start) + Layout.getDesiredWidth(text, start, from, measure)
        val width = Layout.getDesiredWidth(text, from, to, measure)
        if (width <= 0f) return

        // 按代码自身的字号（含标题缩放）围绕基线贴合绘制，矮于行高，上下两行的底色之间才有空隙。
        styled.getSpans(from, from + 1, MetricAffectingSpan::class.java).forEach { it.updateMeasureState(measure) }
        val fm = measure.fontMetrics
        val padY = density
        val padX = AI_INLINE_CODE_PAD_X_DP * density
        // 换行断开的地方也留出内边距，允许略微超出文字区域。
        val bgLeft = (x - padX).coerceAtLeast(left - padX)
        val bgRight = (x + width + padX).coerceAtMost(right + padX)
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

    /** 列表、引用的缩进不包含在 [drawBackground] 的 left 里，需要自己累加。 */
    private fun leadingMargin(text: Spanned, lineStart: Int): Int {
        val first = lineStart == 0 || text[lineStart - 1] == '\n'
        return text.getSpans(lineStart, lineStart + 1, LeadingMarginSpan::class.java)
            .filter { text.getSpanStart(it) <= lineStart && text.getSpanEnd(it) > lineStart }
            .sumOf { it.getLeadingMargin(first) }
    }
}

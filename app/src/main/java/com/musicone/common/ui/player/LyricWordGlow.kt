package com.musicone

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntRect

internal const val LYRIC_GLOW_LEVELS = 4
/** 辉光没赶上第一次绘制时，生成好以后用这么久浮现，不突然亮起。 */
internal const val LYRIC_GLOW_REVEAL_NANOS = 180_000_000L

/** 把辉光强度拆成相邻两档的混合比例；返回较低一档（-1 表示没有）与较高一档的占比。 */
internal fun lyricGlowMix(radius: Float, peak: Float, levels: Int = LYRIC_GLOW_LEVELS): Pair<Int, Float> {
    if (peak <= 0f || radius <= 0f) return -1 to 0f
    val position = (radius / peak).coerceIn(0f, 1f) * levels
    val lower = position.toInt().coerceAtMost(levels - 1)
    return lower - 1 to position - lower
}

/** 等过的辉光按生成后过了多久浮现；提前生成好的直接就是完整强度。 */
internal fun lyricGlowReveal(waited: Boolean, readyAtNanos: Long, nowNanos: Long): Float =
    if (!waited) 1f else ((nowNanos - readyAtNanos).toFloat() / LYRIC_GLOW_REVEAL_NANOS).coerceIn(0f, 1f)

internal class LyricGlowLevel(val bitmap: Bitmap, val dx: Float, val dy: Float)

/** 同一张字形上同一块的几档辉光，重新打开歌词时直接复用。 */
internal class LyricGlowInk {
    var levels: List<LyricGlowLevel>? = null
    var readyAtNanos = 0L
}

/** 裁出这一块字形并按几档半径各模糊一次；只在后台线程调用。 */
internal fun lyricGlowLevels(source: Bitmap, crop: IntRect, peakPx: Float): List<LyricGlowLevel> = runCatching {
    val left = crop.left.coerceIn(0, source.width)
    val top = crop.top.coerceIn(0, source.height)
    val width = crop.right.coerceIn(left, source.width) - left
    val height = crop.bottom.coerceIn(top, source.height) - top
    if (width <= 0 || height <= 0) return@runCatching emptyList()
    val ink = Bitmap.createBitmap(source, left, top, width, height)
    List(LYRIC_GLOW_LEVELS) { index ->
        val radius = (peakPx * (index + 1) / LYRIC_GLOW_LEVELS).coerceAtLeast(.5f)
        val offset = IntArray(2)
        val blur = Paint().apply { maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }
        val bitmap = ink.extractAlpha(blur, offset)
        LyricGlowLevel(bitmap, offset[0].toFloat(), offset[1].toFloat())
    }
}.getOrDefault(emptyList())

/** 词段辉光：轮到这一句或真要亮时才交给后台生成，绘制时只混合相邻两档，主线程不做模糊，全部系统版本表现一致。 */
internal class LyricWordGlow(source: ImageBitmap, crop: IntRect, private val peakPx: Float, color: Color) {
    private val tint = color.toArgb()
    private val ink by lazy(LazyThreadSafetyMode.NONE) { LyricGlowStore.request(source, crop, peakPx) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var waited = false
    /** 还没生成好或正在浮现，要随生成进度重画。 */
    var unsettled = false
        private set

    fun prepare() { ink }

    fun draw(scope: DrawScope, radiusPx: Float) {
        val levels = ink.levels
        if (levels == null) {
            waited = true
            unsettled = true
            LyricGlowStore.awaited()
            return
        }
        val reveal = lyricGlowReveal(waited, ink.readyAtNanos, System.nanoTime())
        unsettled = reveal < 1f
        val (lower, share) = lyricGlowMix(radiusPx, peakPx)
        scope.drawIntoCanvas { canvas ->
            fun paintLevel(index: Int, alpha: Float) {
                val shown = levels.getOrNull(index)?.takeIf { alpha > .002f } ?: return
                paint.color = tint
                paint.alpha = (android.graphics.Color.alpha(tint) * alpha * reveal).toInt().coerceIn(0, 255)
                canvas.nativeCanvas.drawBitmap(shown.bitmap, shown.dx, shown.dy, paint)
            }
            paintLevel(lower, 1f - share)
            paintLevel(lower + 1, share)
        }
    }
}

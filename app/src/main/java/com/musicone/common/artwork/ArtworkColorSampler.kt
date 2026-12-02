package com.musicone

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow
import kotlin.math.roundToInt

internal object ArtworkColorSampler {
    const val GRID_SIDE = 4
    /** 每格按 8×8 个均匀分布的点求平均，细小的深色文字、线条只会把这一格拉暗一点，不会整格取成纯黑。 */
    private const val CELL_SAMPLES = 8

    /** 4×4 区域平均色（按行排列共 16 个）：在线性光空间累加后再转回 sRGB，避免平均后整体偏暗。 */
    fun sampleBitmap(artwork: Bitmap): IntArray {
        val width = artwork.width
        val height = artwork.height
        val side = GRID_SIDE * CELL_SAMPLES
        val xs = IntArray(side) { ((it * 2 + 1).toLong() * width / (side * 2)).toInt().coerceIn(0, width - 1) }
        val red = FloatArray(GRID_SIDE * GRID_SIDE)
        val green = FloatArray(red.size)
        val blue = FloatArray(red.size)
        val alpha = FloatArray(red.size)
        val row = IntArray(width)
        for (sy in 0 until side) {
            val y = ((sy * 2 + 1).toLong() * height / (side * 2)).toInt().coerceIn(0, height - 1)
            artwork.getPixels(row, 0, width, 0, y, width, 1)
            val cellRow = sy / CELL_SAMPLES * GRID_SIDE
            for (sx in 0 until side) {
                val pixel = row[xs[sx]]
                val cell = cellRow + sx / CELL_SAMPLES
                red[cell] += SRGB_TO_LINEAR[AndroidColor.red(pixel)]
                green[cell] += SRGB_TO_LINEAR[AndroidColor.green(pixel)]
                blue[cell] += SRGB_TO_LINEAR[AndroidColor.blue(pixel)]
                alpha[cell] += AndroidColor.alpha(pixel).toFloat()
            }
        }
        val count = (CELL_SAMPLES * CELL_SAMPLES).toFloat()
        return IntArray(red.size) { cell ->
            AndroidColor.argb((alpha[cell] / count).roundToInt().coerceIn(0, 255),
                linearToSrgb(red[cell] / count), linearToSrgb(green[cell] / count), linearToSrgb(blue[cell] / count))
        }
    }

    fun placeholder(identity: ArtworkIdentity): IntArray = IntArray(GRID_SIDE * GRID_SIDE) { index ->
        val x = index % GRID_SIDE
        val y = index / GRID_SIDE
        lerp(Color(identity.start), Color(identity.end), (x + y).toFloat() / ((GRID_SIDE - 1) * 2)).toArgb()
    }
}

/** 封面加载完就提前算好 4×4 十六宫格区域平均色并缓存，打开播放页时直接拿来用。 */
internal object ArtworkColorFieldRepository {
    private val cache = object : LruCache<ArtworkIdentity, IntArray>(48) {}

    fun peek(identity: ArtworkIdentity): IntArray? = synchronized(cache) { cache.get(identity) }

    fun prepare(identity: ArtworkIdentity, artwork: Bitmap?): IntArray? {
        artwork ?: return null
        peek(identity)?.let { return it }
        val field = ArtworkColorSampler.sampleBitmap(artwork)
        synchronized(cache) {
            cache.get(identity)?.let { return it }
            cache.put(identity, field)
        }
        return field
    }
}

private val SRGB_TO_LINEAR = FloatArray(256) { srgbChannelToLinear(it / 255f) }

internal fun srgbChannelToLinear(value: Float): Float =
    if (value <= .04045f) value / 12.92f else ((value + .055f) / 1.055f).toDouble().pow(2.4).toFloat()

internal fun linearChannelToSrgb(value: Float): Float {
    val v = value.coerceIn(0f, 1f)
    return if (v <= .0031308f) v * 12.92f else (1.055 * v.toDouble().pow(1.0 / 2.4) - .055).toFloat()
}

private fun linearToSrgb(value: Float): Int = (linearChannelToSrgb(value) * 255f).roundToInt().coerceIn(0, 255)

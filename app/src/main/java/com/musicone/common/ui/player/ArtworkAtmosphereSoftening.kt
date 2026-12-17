package com.musicone

import android.graphics.Bitmap
import android.util.LruCache
import kotlin.math.cbrt
import kotlin.math.roundToInt
import kotlin.math.tanh

/** 色团亮度与整体平均亮度的最大偏差（OkLab L，0～1）；小偏差几乎不变，越极端压得越狠。 */
internal const val ATMOSPHERE_LIGHTNESS_SPREAD = .18f

/**
 * 背景色场专用的收敛色：在 OkLab 里把各格亮度向整体平均亮度软压缩（tanh 拐点），色相与彩度不变。
 * 白封面里的一小块黑色会变成同一色调里稍深的一团，而不是一个黑洞。透明像素保持原样交给调用方处理。
 */
internal fun softenAtmosphereField(colors: IntArray, spread: Float = ATMOSPHERE_LIGHTNESS_SPREAD): IntArray {
    if (colors.size < 2) return colors.copyOf()
    val labs = colors.map { srgbToOklab(it) }
    val mean = labs.sumOf { it[0].toDouble() }.toFloat() / labs.size
    return IntArray(colors.size) { index ->
        val lab = labs[index]
        val offset = lab[0] - mean
        val lightness = mean + spread * tanh(offset / spread)
        oklabToSrgb(lightness, lab[1], lab[2], colors[index] ushr 24)
    }
}

/** 收敛后的背景色场缓存；原始区域平均色仍由 [ArtworkColorFieldRepository] 提供给音源。 */
internal object ArtworkAtmosphereFieldRepository {
    private val cache = object : LruCache<ArtworkIdentity, IntArray>(48) {}

    fun peek(identity: ArtworkIdentity): IntArray? = synchronized(cache) { cache.get(identity) }
        ?: ArtworkColorFieldRepository.peek(identity)?.let { store(identity, it) }

    fun prepare(identity: ArtworkIdentity, artwork: Bitmap?): IntArray? = peek(identity)
        ?: ArtworkColorFieldRepository.prepare(identity, artwork)?.let { store(identity, it) }

    /** 已取色用收敛色；封面未到时用占位渐变（同样收敛，保证与正式色场同一套规则）。 */
    fun resolve(identity: ArtworkIdentity, artwork: Bitmap?): IntArray =
        prepare(identity, artwork) ?: softenAtmosphereField(ArtworkColorSampler.placeholder(identity))

    private fun store(identity: ArtworkIdentity, raw: IntArray): IntArray {
        val softened = softenAtmosphereField(raw)
        synchronized(cache) {
            cache.get(identity)?.let { return it }
            cache.put(identity, softened)
        }
        return softened
    }
}

internal fun srgbToOklab(color: Int): FloatArray {
    // 直接按位拆分 ARGB，不依赖 android.graphics.Color，便于在 JVM 单测中验证。
    val r = srgbChannelToLinear((color shr 16 and 0xFF) / 255f)
    val g = srgbChannelToLinear((color shr 8 and 0xFF) / 255f)
    val b = srgbChannelToLinear((color and 0xFF) / 255f)
    val l = cbrt(.4122214708f * r + .5363325363f * g + .0514459929f * b)
    val m = cbrt(.2119034982f * r + .6806995451f * g + .1073969566f * b)
    val s = cbrt(.0883024619f * r + .2817188376f * g + .6299787005f * b)
    return floatArrayOf(
        .2104542553f * l + .7936177850f * m - .0040720468f * s,
        1.9779984951f * l - 2.4285922050f * m + .4505937099f * s,
        .0259040371f * l + .7827717662f * m - .8086757660f * s,
    )
}

internal fun oklabToSrgb(lightness: Float, a: Float, b: Float, alpha: Int): Int {
    val l = (lightness + .3963377774f * a + .2158037573f * b).let { it * it * it }
    val m = (lightness - .1055613458f * a - .0638541728f * b).let { it * it * it }
    val s = (lightness - .0894841775f * a - 1.2914855480f * b).let { it * it * it }
    fun channel(linear: Float) = (linearChannelToSrgb(linear) * 255f).roundToInt().coerceIn(0, 255)
    return (alpha shl 24) or
        (channel(4.0767416621f * l - 3.3077115913f * m + .2309699292f * s) shl 16) or
        (channel(-1.2684380046f * l + 2.6097574011f * m - .3413193965f * s) shl 8) or
        channel(-.0041960863f * l - .7034186147f * m + 1.7076147010f * s)
}

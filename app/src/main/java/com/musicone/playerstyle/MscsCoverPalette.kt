package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.musicone.ArtworkColorFieldRepository
import com.musicone.ArtworkColorSampler
import com.musicone.ArtworkIdentity
import com.musicone.MusicTrack
import com.musicone.oklabToSrgb
import com.musicone.rememberPlayerArtwork
import com.musicone.srgbToOklab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.LinkedHashMap
import kotlin.math.hypot
import kotlin.math.pow

/** 颜色字段里引用当前封面的前缀，如 `@cover.dark`、`@cover.onDark/60`。 */
internal const val MSCS_COVER_PREFIX = "@cover."

/** 可用的封面颜色；on 开头的用在同名底色上，保证看得清。 */
internal val MSCS_COVER_COLORS = listOf("average", "onAverage", "accent",
    "dark", "onDark", "accentOnDark", "light", "onLight", "accentOnLight", "muted") + (0..15).map { "cell$it" }

internal data class MscsCoverToken(val name: String, val alpha: Float)

/** 解析封面取色写法；名称不认识或不透明度不在 0～100 时返回 null。 */
internal fun parseMscsCoverToken(raw: String): MscsCoverToken? {
    val text = raw.trim()
    if (!text.startsWith(MSCS_COVER_PREFIX, ignoreCase = true)) return null
    val parts = text.substring(MSCS_COVER_PREFIX.length).split('/')
    if (parts.size > 2) return null
    val name = MSCS_COVER_COLORS.firstOrNull { it.equals(parts[0], ignoreCase = true) } ?: return null
    val percent = if (parts.size == 1) 100f else parts[1].toFloatOrNull()?.takeIf { it in 0f..100f } ?: return null
    return MscsCoverToken(name, percent / 100f)
}

/** 颜色随设置值表一起传入，解析器不需要知道当前歌曲。 */
internal fun resolveMscsCoverColor(raw: String, values: Map<String, Any>): Color? {
    val token = parseMscsCoverToken(raw) ?: return null
    val argb = values[MSCS_COVER_PREFIX + token.name] as? Int ?: return null
    return Color(argb).copy(alpha = token.alpha)
}

/** 布局或设置选项里是否用到封面取色；没用到就不取色。 */
internal fun mscsUsesCover(pack: MscsPackage): Boolean =
    pack.manifest.toString().contains(MSCS_COVER_PREFIX, ignoreCase = true) ||
        pack.assets.any { (path, bytes) -> path.startsWith("layouts/") &&
            bytes.decodeToString().contains(MSCS_COVER_PREFIX, ignoreCase = true) }

/** 封面调色内存缓存：相同封面直接复用，不重复做 OKLab 计算。 */
private object MscsCoverPaletteCache {
    private val entries = object : LinkedHashMap<ArtworkIdentity, Map<String, Any>>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ArtworkIdentity, Map<String, Any>>?) = size > 24
    }

    @Synchronized fun get(identity: ArtworkIdentity): Map<String, Any>? = entries[identity]

    @Synchronized fun put(identity: ArtworkIdentity, palette: Map<String, Any>) { entries[identity] = palette }
}

/** 跟随播放页实际显示的封面：命中缓存直接取，未命中移到后台线程计算，切歌首帧不阻塞主线程。 */
@Composable
internal fun rememberMscsCoverPalette(track: MusicTrack): Map<String, Any> {
    val frame by rememberPlayerArtwork(track)
    val cached = MscsCoverPaletteCache.get(frame.identity)
    var resolved by remember {
        mutableStateOf(
            cached ?: ArtworkColorFieldRepository.peek(frame.identity)?.let { field ->
                mscsCoverPalette(field).also { MscsCoverPaletteCache.put(frame.identity, it) }
            } ?: mscsCoverPalette(ArtworkColorSampler.placeholder(frame.identity)),
        )
    }
    LaunchedEffect(frame) {
        val hit = MscsCoverPaletteCache.get(frame.identity)
        if (hit != null) { resolved = hit; return@LaunchedEffect }
        val palette = withContext(Dispatchers.Default) {
            val field = ArtworkColorFieldRepository.peek(frame.identity)
                ?: ArtworkColorFieldRepository.prepare(frame.identity, frame.bitmap)
                ?: ArtworkColorSampler.placeholder(frame.identity)
            mscsCoverPalette(field)
        }
        MscsCoverPaletteCache.put(frame.identity, palette)
        resolved = palette
    }
    return cached ?: resolved
}

/**
 * 从封面色场得到一组可直接使用的颜色。深浅底色固定在很暗／很亮的区间，
 * 再按对比度推导文字与强调色，因此任何封面都能看清。
 */
internal fun mscsCoverPalette(field: IntArray): Map<String, Any> {
    val labs = field.filter { it ushr 24 >= 128 }.map(::srgbToOklab)
        .ifEmpty { listOf(floatArrayOf(.45f, 0f, 0f)) }
    fun mean(axis: Int) = labs.sumOf { it[axis].toDouble() }.toFloat() / labs.size
    val average = floatArrayOf(mean(0), mean(1), mean(2))
    // 太暗或太亮的小块即使彩度高也看不出颜色，选强调色时降低权重。
    val vivid = labs.maxBy { hypot(it[1], it[2]) * (1f - kotlin.math.abs(it[0] - .62f)).coerceAtLeast(.2f) }
    val dark = tone(average, .22f, .05f)
    val light = tone(average, .94f, .03f)
    val averageColor = oklabToSrgb(average[0], average[1], average[2], 255)
    val onDark = tone(average, .96f, .015f)
    val onLight = tone(average, .24f, .04f)
    val onAverage = listOf(onDark, onLight).maxBy { mscsContrast(it, averageColor) }.let {
        if (mscsContrast(it, averageColor) >= MSCS_MIN_CONTRAST) it
        else listOf(WHITE, BLACK).maxBy { pure -> mscsContrast(pure, averageColor) }
    }
    return mapOf(
        "muted" to tone(average, average[0], .035f),
        "average" to averageColor, "onAverage" to onAverage,
        "accent" to oklabToSrgb(vivid[0], vivid[1], vivid[2], 255),
        "dark" to dark, "onDark" to onDark,
        "accentOnDark" to readable(vivid, dark, maxOf(vivid[0], .7f), .02f, onDark),
        "light" to light, "onLight" to onLight,
        "accentOnLight" to readable(vivid, light, minOf(vivid[0], .58f), -.02f, onLight),
    ).mapKeys { MSCS_COVER_PREFIX + it.key }.toMutableMap().apply {
        for (i in 0..15) put("@cover.cell$i", field.getOrNull(i)?.takeIf { it ushr 24 >= 128 } ?: averageColor)
    }
}

/** WCAG 正文对比度下限。 */
internal const val MSCS_MIN_CONTRAST = 4.5f
private const val WHITE = -0x1
private const val BLACK = -0x1000000

private fun tone(source: FloatArray, lightness: Float, maxChroma: Float): Int {
    val chroma = hypot(source[1], source[2])
    val scale = if (chroma > maxChroma) maxChroma / chroma else 1f
    return oklabToSrgb(lightness, source[1] * scale, source[2] * scale, 255)
}

/** 保持色相，只调亮度直到在底色上看得清。 */
private fun readable(source: FloatArray, surface: Int, start: Float, step: Float, fallback: Int): Int {
    var lightness = start
    while (lightness in .05f..1f) {
        val color = oklabToSrgb(lightness, source[1], source[2], 255)
        if (mscsContrast(color, surface) >= MSCS_MIN_CONTRAST) return color
        lightness += step
    }
    return fallback
}

internal fun mscsContrast(first: Int, second: Int): Float {
    fun channel(value: Int): Double = (value / 255.0).let {
        if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4)
    }
    fun luminance(color: Int) = .2126 * channel(color shr 16 and 0xFF) +
        .7152 * channel(color shr 8 and 0xFF) + .0722 * channel(color and 0xFF)
    val a = luminance(first) + .05
    val b = luminance(second) + .05
    return (maxOf(a, b) / minOf(a, b)).toFloat()
}

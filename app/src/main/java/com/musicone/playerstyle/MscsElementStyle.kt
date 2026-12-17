package com.musicone.playerstyle

import com.musicone.LyricRowAlign
import com.musicone.LyricStyleOverride
import com.musicone.LyricWordEffects
import com.musicone.PlayerOverscrollStyle
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostElementStyle
import org.json.JSONObject

/** 元素 style 里的数值字段及其范围；超出范围收到边界，与布局数值一致。 */
internal val MSCS_STYLE_NUMBERS = linkedMapOf(
    "fontSize" to 6.0..240.0,
    "fontWeight" to 100.0..900.0,
    "lineHeight" to 0.8..3.0,
    "spacing" to 0.0..80.0,
    "corner" to 0.0..500.0,
    "iconSize" to 12.0..96.0,
    "thickness" to 1.0..24.0,
)

internal val MSCS_STYLE_COLORS = listOf("color", "activeColor", "unplayedColor", "trackColor", "background")
internal val MSCS_STYLE_FLAGS = listOf("circle", "translation")
internal val MSCS_STYLE_ALIGNS = setOf("left", "center", "right")

/** 校验样式对象；不认识的字段忽略，认识的字段类型不对则拒绝导入。 */
internal fun normalizeMscsStyle(style: JSONObject, label: String, settings: Map<String, JSONObject>) {
    MSCS_STYLE_NUMBERS.forEach { (key, range) ->
        if (key == "corner" && mscsScreenCornerSupported(style.opt(key))) return@forEach
        clampMscsLayoutNumber(style, key, range.start, range.endInclusive, label, null, settings)
    }
    for (key in MSCS_STYLE_COLORS) if (hasMscsValue(style, key)) validateMscsColorField(style, key, label, settings)
    for (key in MSCS_STYLE_FLAGS) if (hasMscsValue(style, key)) mscsGuard { when (val raw = style.get(key)) {
        is Boolean -> Unit
        is String -> {
            val binding = parseMscsSettingBinding(raw)
            require(binding != null && settings.containsKey(binding)) { "$label.$key 必须是 true、false 或已声明的设置绑定" }
        }
        else -> throw IllegalArgumentException("$label.$key 必须是 true、false 或已声明的设置绑定")
    } }
    if (hasMscsValue(style, "align")) mscsGuard {
        val align = requireMscsString(style, "align", label)
        require(align in MSCS_STYLE_ALIGNS) { "$label.align 不支持：$align，可用：${MSCS_STYLE_ALIGNS.joinToString("、")}" }
    }
}

/** extended 为 true 时连同歌词的细调字段一起读；不带状态单独解析时为 false。 */
internal fun parseMscsStyle(style: JSONObject, values: Map<String, Any>, extended: Boolean = false): HostElementStyle {
    fun added(key: String): Float? = if (!extended) null else MSCS_EXTENDED_STYLE_NUMBERS.getValue(key).let { range ->
        resolveMscsFloat(style.optionalValue(key), values)?.coerceIn(range.start.toFloat(), range.endInclusive.toFloat()) }
    fun number(key: String): Float? {
        val range = MSCS_STYLE_NUMBERS.getValue(key)
        return resolveMscsFloat(style.optionalValue(key), values)
            ?.coerceIn(range.start.toFloat(), range.endInclusive.toFloat())
    }
    fun color(key: String) = parseMscsColor(style.optionalValue(key), values)
    fun flag(key: String) = resolveMscsFloat(style.optionalValue(key), values)?.let { it != 0f }
    val align = style.optionalTrimmedString("align")
    val fontSize = number("fontSize")
    val weight = number("fontWeight")?.toInt()
    val lineHeight = number("lineHeight")
    return HostElementStyle(
        fontSize = fontSize,
        fontWeight = weight,
        lineHeight = lineHeight,
        letterSpacing = added("letterSpacing"),
        vertical = extended && (resolveMscsFloat(style.optionalValue("vertical"), values)?.let { it != 0f } == true),
        align = when (align) {
            "left" -> HostElementAlign.LEFT
            "center" -> HostElementAlign.CENTER
            "right" -> HostElementAlign.RIGHT
            else -> null
        },
        color = color("color"),
        activeColor = color("activeColor"),
        iconSize = number("iconSize"),
        background = color("background"),
        corner = (if (extended) mscsScreenCorner(style.optionalValue("corner"), values) else null) ?: number("corner"),
        circle = flag("circle") == true,
        thickness = number("thickness"),
        trackColor = color("trackColor"),
        overscroll = if (!extended) null else (style.optionalValue("overscroll") as? JSONObject)?.let { parseMscsOverscroll(it, values) }
            ?: PlayerOverscrollStyle().takeIf { flag("overscroll") == true },
        lyrics = LyricStyleOverride(
            fontSize = fontSize,
            lineHeight = lineHeight,
            spacingDp = number("spacing"),
            fontWeight = weight,
            activeFontWeight = added("activeFontWeight")?.toInt(),
            playedColor = if (extended) color("playedColor") else null,
            align = when (align) {
                "left" -> LyricRowAlign.LEFT
                "center" -> LyricRowAlign.CENTER
                "right" -> LyricRowAlign.RIGHT
                else -> null
            },
            unplayedColor = color("unplayedColor"),
            translation = flag("translation"),
            position = added("position"),
            activeScale = added("activeScale"),
            lines = added("lines")?.toInt() ?: 0,
            farBlur = extended && flag("farBlur") == true,
            translationSp = added("translationSize"),
            translationColor = if (extended) color("translationColor") else null,
            farOpacity = added("farOpacity"),
            words = LyricWordEffects(softEdgeDp = added("wordSoftEdge"), glowColor = if (extended) color("glowColor") else null),
        ).takeIf { it != LyricStyleOverride() },
    )
}

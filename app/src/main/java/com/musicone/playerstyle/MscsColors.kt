package com.musicone.playerstyle

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject

/** 引用清单颜色表的写法，如 `@color.ink`、`@color.ink/60`。 */
internal const val MSCS_COLOR_PREFIX = "@color."
internal const val MSCS_MAX_COLORS = 48

private class MscsColorToken(val key: String, val alpha: Float)

private fun mscsColorToken(raw: String): MscsColorToken? {
    val text = raw.trim()
    if (!text.startsWith(MSCS_COLOR_PREFIX)) return null
    val parts = text.split('/')
    if (parts.size > 2) return null
    val percent = if (parts.size == 1) 100f else parts[1].toFloatOrNull()?.takeIf { it in 0f..100f } ?: return null
    return MscsColorToken(parts[0], percent / 100f)
}

/**
 * 校验清单的 colors：每一项是一个颜色，或分别写 light、dark。
 * 返回可引用的名字，混进设置键表里一起传给布局校验；名字带前缀，不会和设置重名。
 */
internal fun validateMscsColors(manifest: JSONObject, settings: Map<String, JSONObject>): Map<String, JSONObject> {
    if (!hasMscsValue(manifest, "colors")) return emptyMap()
    val colors = requireNotNull(manifest.optJSONObject("colors")) { "清单 colors 必须是对象" }
    require(colors.length() <= MSCS_MAX_COLORS) { "清单 colors 最多 $MSCS_MAX_COLORS 个" }
    return colors.keys().asSequence().toList().associate { name ->
        require(MSCS_SAFE_ID.matches(name)) { "清单 colors 的名字无效：$name" }
        val pair = colors.optJSONObject(name)
        if (pair == null) validateMscsColorField(colors, name, "清单 colors", settings)
        else for (side in listOf("light", "dark")) {
            require(hasMscsValue(pair, side)) { "清单 colors.$name 缺少 $side" }
            validateMscsColorField(pair, side, "清单 colors.$name", settings)
        }
        MSCS_COLOR_PREFIX + name to JSONObject()
    }
}

/** 返回 true 表示这是颜色表引用且已经确认存在。 */
internal fun checkMscsColorReference(raw: String, known: Set<String>, label: String): Boolean {
    if (!raw.trim().startsWith(MSCS_COLOR_PREFIX)) return false
    val token = mscsColorToken(raw)
    require(token != null && token.key in known) { "$label 引用了未定义的颜色：$raw" }
    return true
}

/** 按应用当前的深浅色取出整张颜色表；颜色表里可以再用封面取色和设置。 */
internal fun mscsColorValues(manifest: JSONObject, values: Map<String, Any>, dark: Boolean): Map<String, Any> {
    val colors = manifest.optJSONObject("colors") ?: return emptyMap()
    return colors.keys().asSequence().mapNotNull { name ->
        val raw = colors.optJSONObject(name)?.opt(if (dark) "dark" else "light") ?: colors.opt(name)
        parseMscsColor(raw, values)?.let { MSCS_COLOR_PREFIX + name to it.toArgb() }
    }.toMap()
}

internal fun resolveMscsNamedColor(raw: String, values: Map<String, Any>): Color? {
    val token = mscsColorToken(raw) ?: return null
    val color = Color(values[token.key] as? Int ?: return null)
    return color.copy(alpha = color.alpha * token.alpha)
}

package com.musicone.playerstyle

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** 自定义播放器设置偏好的 SharedPreferences 文件名。 */
internal const val MSCS_PREFERENCES_NAME = "mscs_preferences"

/** manifest.settings 中支持的设置控件类型。 */
internal enum class MscsSettingType { SWITCH, SLIDER, CHOICE, COLOR, IMAGE }

/** manifest.settings 里一条设置项的解析结果。 */
internal data class MscsSettingDefinition(
    val key: String,
    val label: String,
    val type: MscsSettingType,
    val defaultValue: Any,
    val min: Float = 0f,
    val max: Float = 1f,
    val options: List<String> = emptyList(),
)

/** 按 manifest.settings 的顺序解析设置项，键缺失或类型未知的条目直接跳过。 */
internal fun parseMscsSettings(manifest: JSONObject): List<MscsSettingDefinition> {
    val settings = manifest.optJSONArray("settings") ?: return emptyList()
    val result = ArrayList<MscsSettingDefinition>(settings.length())
    val seenKeys = HashSet<String>()
    for (index in 0 until settings.length()) {
        val item = settings.optJSONObject(index) ?: continue
        val key = item.optString("key")
        if (key.isBlank() || !seenKeys.add(key)) continue
        val type = when (item.optString("type").trim().lowercase()) {
            "switch" -> MscsSettingType.SWITCH
            "slider" -> MscsSettingType.SLIDER
            "choice" -> MscsSettingType.CHOICE
            "color" -> MscsSettingType.COLOR
            "image" -> MscsSettingType.IMAGE
            else -> continue
        }
        val label = item.optString("label").trim().ifEmpty { key }
        result += when (type) {
            MscsSettingType.SWITCH -> MscsSettingDefinition(
                key = key,
                label = label,
                type = type,
                defaultValue = normalizeSwitch(item.opt("default"), false),
            )

            MscsSettingType.SLIDER -> {
                val min = finiteFloat(item.opt("min"), 0f)
                val rawMax = finiteFloat(item.opt("max"), 1f)
                // 区间非法时补足一步，避免滑条换算除以零。
                val max = if (rawMax > min) rawMax else min + 1f
                val default = normalizeSlider(item.opt("default"), min, max, min)
                MscsSettingDefinition(key, label, type, default, min, max)
            }

            MscsSettingType.COLOR, MscsSettingType.IMAGE ->
                MscsSettingDefinition(key, label, type, item.optString("default").trim())

            MscsSettingType.CHOICE -> {
                val rawOptions = item.optJSONArray("options")
                val options = buildList {
                    if (rawOptions != null) {
                        for (optionIndex in 0 until rawOptions.length()) {
                            val option = rawOptions.optString(optionIndex)
                            if (option.isNotEmpty() && option !in this) add(option)
                        }
                    }
                }
                val rawDefault = item.opt("default")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
                val resolvedOptions = options.ifEmpty { listOf(rawDefault) }
                val default = rawDefault.takeIf { it in resolvedOptions } ?: resolvedOptions.first()
                MscsSettingDefinition(key, label, type, default, options = resolvedOptions)
            }
        }
    }
    return result
}

/** 把任意来源的值收敛到设置项声明的类型和范围内。 */
internal fun normalizeMscsValue(definition: MscsSettingDefinition, raw: Any?): Any = when (definition.type) {
    MscsSettingType.SWITCH -> normalizeSwitch(raw, definition.defaultValue as Boolean)
    MscsSettingType.SLIDER -> normalizeSlider(
        raw = raw,
        min = definition.min,
        max = definition.max.takeIf { it > definition.min } ?: (definition.min + 1f),
        fallback = definition.defaultValue as Float,
    )

    MscsSettingType.COLOR -> (raw as? String)?.takeIf { parseMscsColor(it, emptyMap()) != null } ?: definition.defaultValue
    MscsSettingType.IMAGE -> (raw as? String)?.takeIf {
        it.startsWith(MSCS_USER_IMAGE) && MSCS_SAFE_ID.matches(it.removePrefix(MSCS_USER_IMAGE)) } ?: definition.defaultValue

    MscsSettingType.CHOICE -> {
        val default = definition.defaultValue as String
        (raw as? String)?.takeIf { it in definition.options } ?: default
    }
}

/** 读取一份以 styleKey 隔离的 JSON 值串；缺失、损坏或越界都回落到默认值。 */
internal fun decodeMscsValues(raw: String?, definitions: List<MscsSettingDefinition>): Map<String, Any> {
    val stored = raw?.takeIf { it.isNotBlank() }?.let { text ->
        runCatching { JSONObject(text) }.getOrNull()
    }
    val values = LinkedHashMap<String, Any>(definitions.size)
    definitions.forEach { definition ->
        values[definition.key] = normalizeMscsValue(definition, stored?.opt(definition.key))
    }
    return values
}

/** 编码为紧凑 JSON，开关存布尔、滑块存数值、选项存字符串。 */
internal fun encodeMscsValues(values: Map<String, Any>): String {
    val json = JSONObject()
    values.forEach { (key, value) ->
        when (value) {
            is Boolean -> json.put(key, value)
            is Number -> {
                val number = value.toDouble()
                if (number.isFinite()) json.put(key, number) else json.put(key, JSONObject.NULL)
            }

            else -> json.put(key, value.toString())
        }
    }
    return json.toString()
}

/** 每个 styleKey 单独占一个偏好键，互不覆盖。 */
internal fun mscsStorageKey(styleKey: String): String = "values:$styleKey"

/**
 * 设置值的读写入口：值以 JSON 字符串整份保存，写入后通过 SharedPreferences 监听实时同步到所有读取方。
 * 读写拆成回调后，单测无需依赖 Android 偏好实现。
 */
internal class MscsValueStore(
    private val readRaw: (String) -> String?,
    private val writeRaw: (String, String) -> Unit,
) {
    fun read(styleKey: String, definitions: List<MscsSettingDefinition>): Map<String, Any> =
        decodeMscsValues(readRaw(mscsStorageKey(styleKey)), definitions)

    fun update(
        styleKey: String,
        definitions: List<MscsSettingDefinition>,
        key: String,
        rawValue: Any,
    ): Map<String, Any> = updateAll(styleKey, definitions, mapOf(key to rawValue))

    fun updateAll(styleKey: String, definitions: List<MscsSettingDefinition>, changes: Map<String, Any>): Map<String, Any> {
        val current = read(styleKey, definitions)
        val next = LinkedHashMap(current)
        for (definition in definitions) {
            val value = changes[definition.key] ?: continue
            next[definition.key] = normalizeMscsValue(definition, value)
        }
        if (next != current) writeRaw(mscsStorageKey(styleKey), encodeMscsValues(next))
        return next
    }
}

/** 创建绑定到应用私有 SharedPreferences 的读写器。 */
internal fun createMscsValueStore(preferences: SharedPreferences): MscsValueStore = MscsValueStore(
    readRaw = { key -> preferences.getString(key, null) },
    writeRaw = { key, raw -> preferences.edit().putString(key, raw).apply() },
)

/** 自定义播放器设置偏好只保存在本机。 */
internal fun mscsPreferences(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(MSCS_PREFERENCES_NAME, Context.MODE_PRIVATE)

private fun normalizeSwitch(raw: Any?, fallback: Boolean): Boolean = when (raw) {
    is Boolean -> raw
    is String -> when (raw.trim().lowercase()) {
        "true" -> true
        "false" -> false
        else -> fallback
    }

    is Number -> raw.toDouble() != 0.0
    else -> fallback
}

private fun normalizeSlider(raw: Any?, min: Float, max: Float, fallback: Float): Float {
    val number = when (raw) {
        is Number -> raw.toFloat()
        is String -> raw.trim().toFloatOrNull()
        else -> null
    }
    val value = number?.takeIf { it.isFinite() } ?: fallback
    return value.coerceIn(min, max)
}

private fun finiteFloat(raw: Any?, fallback: Float): Float = when (raw) {
    is Number -> raw.toFloat().takeIf { it.isFinite() } ?: fallback
    is String -> raw.trim().toFloatOrNull()?.takeIf { it.isFinite() } ?: fallback
    else -> fallback
}
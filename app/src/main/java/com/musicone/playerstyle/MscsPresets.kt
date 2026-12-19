package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/**
 * 预设包：只含组件、主题变量和素材的 .mscs，本身不是播放器。
 * 播放器引用时整份复制进自己的清单（组件名、变量名、素材路径都加上引用名前缀），
 * 运行期仍走普通组件展开，宿主不认识也不内置任何具体预设。
 */
internal const val MSCS_PRESET_FORMAT = "musicone-preset"
private const val MAX_PRESET_COMPONENTS = 64

internal fun isMscsPreset(manifest: JSONObject) = manifest.optString("format") == MSCS_PRESET_FORMAT

/** 预设清单校验：标识、名称、组件定义和素材路径。组件内部的字段在被播放器使用时随布局一起校验。 */
internal fun validateMscsPreset(pack: MscsPackage) {
    val manifest = pack.manifest
    require(isMscsPreset(manifest)) { "不是预设包" }
    require(manifest.optInt("schemaVersion") == 2) { "预设需要 schemaVersion 2" }
    require(isSafeMscsId(manifest.optString("id"))) { "预设 id 只能用字母、数字、点、下划线和连字符" }
    require(manifest.optString("name").trim().length in 1..80) { "预设 name 需要 1～80 个字" }
    require(manifest.optString("description").length <= 500) { "预设 description 最多 500 字" }
    require(!manifest.has("layouts")) { "预设不能包含 layouts，请把元素写成 components" }
    val components = manifest.optJSONObject("components")
    val tokens = manifest.optJSONObject("tokens")
    require((components?.length() ?: 0) > 0 || (tokens?.length() ?: 0) > 0) { "预设至少要有一个组件或主题变量" }
    components?.let { obj ->
        require(obj.length() <= MAX_PRESET_COMPONENTS) { "预设最多 $MAX_PRESET_COMPONENTS 个组件" }
        obj.keys().forEach { name ->
            require(MscsName.matches(name)) { "组件名 $name 只能用字母、数字和下划线" }
            val definition = obj.optJSONObject(name) ?: throw IllegalArgumentException("组件 $name 必须是对象")
            require(definition.opt("element") is JSONObject) { "组件 $name 缺少 element" }
        }
    }
    tokens?.keys()?.forEach { name ->
        require(MscsName.matches(name)) { "主题变量名 $name 只能用字母、数字和下划线" }
        val value = tokens.get(name)
        require(value is Number || value is String || value is Boolean) { "主题变量 $name 需要标量" }
    }
    for ((path, bytes) in pack.assets) {
        require(isSafeMscsAssetPath(path) && path.startsWith("assets/")) { "预设素材必须放在 assets/ 下：$path" }
        require(bytes.size.toLong() <= mscsAssetByteLimit(path)) { "预设素材过大：$path" }
    }
}

internal fun blankPresetManifest(id: String, name: String): JSONObject = JSONObject()
    .put("format", MSCS_PRESET_FORMAT).put("schemaVersion", 2).put("id", id).put("name", name)
    .put("version", "1.0").put("components", JSONObject())

/**
 * 把预设整份复制进播放器，引用名 [key] 作为前缀：组件 `key.名称`、主题变量 `@token.key.名称`、
 * 素材 `assets/presets/key/…`。同名引用再次复制时先清掉旧的那一份，相当于更新。
 */
internal fun embedMscsPreset(player: MscsPackage, preset: MscsPackage, key: String): MscsPackage {
    require(MscsName.matches(key)) { "引用名 $key 只能用字母、数字和下划线" }
    validateMscsPreset(preset)
    val manifest = deepCopyMscsJson(player.manifest)
    val prefix = "$key."
    val assetPrefix = "assets/presets/$key/"
    val source = preset.manifest
    val names = source.optJSONObject("components")?.keys()?.asSequence()?.toSet().orEmpty()
    val tokenNames = source.optJSONObject("tokens")?.keys()?.asSequence()?.toSet().orEmpty()
    val assetMap = preset.assets.keys.associateWith { assetPrefix + it.removePrefix("assets/") }

    fun rewrite(value: Any): Any = when (value) {
        is String -> when {
            value.startsWith("@token.") && value.substringAfter('.') in tokenNames -> "@token.$prefix" + value.substringAfter('.')
            value in assetMap -> assetMap.getValue(value)
            else -> value
        }
        is JSONArray -> JSONArray().apply { repeat(value.length()) { put(rewrite(value.get(it))) } }
        is JSONObject -> JSONObject().apply {
            value.keys().forEach { field ->
                val item = value.get(field)
                // 预设内部互相引用的组件同样加前缀。
                put(field, if (field == "use" && item is String && item in names) prefix + item else rewrite(item))
            }
        }
        else -> value
    }

    fun merge(field: String, incoming: JSONObject?) {
        val target = manifest.optJSONObject(field) ?: JSONObject()
        target.keys().asSequence().toList().filter { it.startsWith(prefix) }.forEach(target::remove)
        incoming?.keys()?.forEach { target.put(prefix + it, rewrite(incoming.get(it))) }
        if (target.length() > 0) manifest.put(field, target) else manifest.remove(field)
    }
    merge("components", source.optJSONObject("components"))
    merge("tokens", source.optJSONObject("tokens"))

    val presets = manifest.optJSONObject("presets") ?: JSONObject()
    presets.put(key, JSONObject().put("id", source.optString("id")).put("name", source.optString("name"))
        .put("version", source.optString("version")))
    manifest.put("presets", presets)
    // 组件只在可颂能力下展开。
    manifest.put("capability", "croissant").put("schemaVersion", 2)

    val assets = player.assets.filterKeys { !it.startsWith(assetPrefix) }.toMutableMap()
    preset.assets.forEach { (path, bytes) -> assets[assetMap.getValue(path)] = bytes }
    return MscsPackage(manifest, assets)
}

/** 预设库与 Mio 用的摘要。 */
internal fun mscsPresetSummary(manifest: JSONObject): JSONObject = JSONObject()
    .put("id", manifest.optString("id")).put("name", manifest.optString("name"))
    .put("version", manifest.optString("version")).put("description", manifest.optString("description"))
    .put("components", JSONArray(manifest.optJSONObject("components")?.keys()?.asSequence()?.toList().orEmpty()))
    .put("tokens", JSONArray(manifest.optJSONObject("tokens")?.keys()?.asSequence()?.toList().orEmpty()))

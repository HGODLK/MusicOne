package com.musicone.playerstyle

import java.security.MessageDigest
import org.json.JSONObject

/** 仅显式声明默认能力的作品检查分级。未声明的历史文件沿用原有校验。 */
internal fun requireDefaultLayout(layout: JSONObject, label: String) {
    fun check(value: JSONObject, fields: List<String>) {
        fields.firstOrNull(value::has)?.let { error ->
            throw IllegalArgumentException("$label.$error 需要进阶能力，请用 set_manifest 设置 capability=croissant")
        }
    }
    check(layout, listOf("hostGestures", "variables", "commands", "retainOnClose", "systemBars", "automixColor", "onIdle", "timelines"))
    val fields = listOf("gestures", "draw", "minWidthDp", "maxWidthDp", "minHeightDp", "maxHeightDp")
    fun children(root: JSONObject) {
        val elements = root.optJSONArray("elements") ?: return
        for (index in 0 until elements.length()) {
            val node = elements.optJSONObject(index) ?: continue
            val type = node.optString("type")
            require(type != "viewport" && type != "stack") { "$label.$type 需要进阶能力，请设置 capability=croissant" }
            check(node, fields)
            children(node)
            node.optJSONObject("item")?.let(::children)
        }
    }
    children(layout)
}

internal const val SCRIPT_LIMIT = 512 * 1024

/** 只有显式声明可颂进阶能力和入口的作品才能运行，历史 script 字段始终视为数据。 */
internal fun mscsProgram(pack: MscsPackage): ByteArray? {
    val manifest = pack.manifest
    if (manifest.optString("capability") == "default") require(!manifest.has("runtime")) { "脚本需要 capability=croissant" }
    if (manifest.optString("capability") != "croissant" || !manifest.has("runtime")) return null
    require(manifest.optInt("schemaVersion") == 2) { "脚本需要可颂能力 2" }
    val spec = requireNotNull(manifest.optJSONObject("runtime")) { "runtime 必须是对象" }
    require(spec.opt("language") == "luau" && spec.opt("apiVersion") in setOf(1, 2)) { "不支持的脚本运行时" }
    require(spec.optString("mode", "viewport") in setOf("logic", "viewport")) { "runtime.mode 只能为 logic 或 viewport" }
    require(spec.optString("mode") != "logic" || spec.optInt("apiVersion") == 2) { "逻辑脚本需要 API 2" }
    require(!spec.has("frames") || spec.opt("frames") is Boolean && spec.optString("mode") == "logic") {
        "runtime.frames 只适用于逻辑脚本，值为布尔类型"
    }
    val entry = spec.optString("entry")
    require(Regex("""scripts/[A-Za-z0-9_-]+\.luau""").matches(entry)) { "脚本路径无效" }
    val source = requireNotNull(pack.assets[entry]) { "找不到脚本入口" }
    require(source.size in 1..SCRIPT_LIMIT && source.none { it == 0.toByte() }) { "需要非空且不超过 512 KiB 的文本源码" }
    require(runCatching { source.decodeToString(throwOnInvalidSequence = true).isNotBlank() }.getOrDefault(false))
    val lyrics = spec.opt("lyrics") == true
    require(!spec.has("lyrics") || spec.opt("lyrics") is Boolean) { "runtime.lyrics 必须是布尔值" }
    require(!lyrics || spec.optInt("apiVersion") == 2) { "歌词数据需要 runtime.apiVersion=2" }
    return if (spec.optInt("apiVersion") == 2) namedScriptInput(source, lyrics, spec.optString("mode") == "logic") else source
}

internal class ScriptProgram(source: ByteArray, key: String, val settings: ScriptSettings? = null, val stageInputs: Boolean = false,
    val lyricInputs: Boolean = false, val logic: Boolean = false, val namedInput: Boolean = false, val frames: Boolean = false) {
    var diagnostic = "未启动"
    var lastEvent = ""
    var warning = ""
    var dropped = 0
    var lastCostMs = 0L
    val source = if (settings == null) source else scriptWithSettings(source)
    val lineOffset = (if (namedInput) 3 else 0) + if (settings == null) 0 else scriptWithSettings(byteArrayOf(0)).takeWhile { it.toInt() != 0 }
        .count { it == 10.toByte() }
    val store = "player_script_" + MessageDigest.getInstance("SHA-256").apply {
        update(key.encodeToByteArray())
    }.digest(source).joinToString("") { "%02x".format(it) }
    var memory = ""
}

private val gestureInputs = listOf("x", "y", "deltaX", "deltaY", "angle", "rotation", "scale", "velocity", "pressed")

internal fun scriptInputs(env: MscsEnvironment): List<Float> = buildList {
    for (key in gestureInputs) add(env.runtime.controls.read("@gesture.$key") ?: 0f)
    with(env.context.safeDrawingInsets) { add(left.value); add(top.value); add(right.value); add(bottom.value) }
    for (key in listOf("bass", "mid", "treble", "beat")) add(env.signals.value("@audio.$key"))
}

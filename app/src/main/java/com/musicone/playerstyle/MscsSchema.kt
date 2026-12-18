package com.musicone.playerstyle

import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import kotlin.math.floor

/** MSCS（MusicOne 播放器布局包）清单的格式标识。 */
internal const val MSCS_FORMAT = "musicone-player"

/** 支持的最高布局协议版本；高于该版本的清单直接拒绝，避免误读未知语义。 */
internal const val MSCS_SCHEMA_VERSION = 2

/** 支持的播放页布局形态；允许只提供平板形态。 */
/** 归档本身完好，只是内容不合规范或这一版还不认识；保存着的包不能因此当成损坏。 */
internal class MscsContentException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

internal val MSCS_LAYOUT_FORMS = listOf(
    "phonePortrait",
    "phoneLandscape",
    "phoneLandscapeReverse",
    "tabletPortrait",
    "tabletLandscape",
)

internal val MSCS_ELEMENT_TYPES = setOf(
    "artwork", "title", "artist", "controls", "progress", "time",
    "lyrics", "favorite", "queue", "menu", "settings", "playPause",
)

internal val MSCS_ELEMENT_ANCHORS = setOf(
    "center", "topLeft", "topCenter", "topRight",
    "centerLeft", "centerRight",
    "bottomLeft", "bottomCenter", "bottomRight",
)

internal val MSCS_BACKGROUND_TYPES = setOf("solid", "gradient", "image", "flow")
internal val MSCS_SETTING_TYPES = setOf("switch", "slider", "choice")

// 以下上限用于约束第三方布局包：防止超大坐标、超多元素、超大图片或超大模糊拖垮界面。
internal const val MSCS_MAX_SETTING_COUNT = 64
internal const val MSCS_MAX_SETTING_OPTIONS = 64
internal const val MSCS_MAX_LAYOUT_BYTES = 256 * 1024
internal const val MSCS_MAX_IMAGE_BYTES = 4 * 1024 * 1024
internal const val MSCS_MAX_IMAGE_DIMENSION = 4096
internal const val MSCS_MAX_IMAGE_PIXELS = 16_777_216L
internal const val MSCS_MAX_BLUR_DP = 64.0
internal const val MSCS_MAX_OFFSET_DP = 2000.0
internal const val MSCS_MAX_SIZE_DP = 2000.0
/** 比例坐标范围；校验与渲染共用，放宽时两边才不会对不上。 */
internal const val MSCS_MIN_POSITION = -1.0
internal const val MSCS_MAX_POSITION = 2.0
internal const val MSCS_MAX_SETTING_VALUE = 10_000.0
internal const val MSCS_MAX_ASSET_PATH_LENGTH = 200

// 安全标识符与资源路径：仅允许 ASCII 安全字符，禁止空白、反斜杠、“..”与绝对路径，防止越界读取。
internal val MSCS_SAFE_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
private val MSCS_LAYOUT_PATH = Regex("layouts/[A-Za-z0-9][A-Za-z0-9._-]*\\.json")
private val MSCS_SAFE_ASSET_SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

/**
 * 校验整个 MSCS 包，并就地补齐格式声明、裁剪数值。
 *
 * 没写 schemaVersion 时按旧版 1 处理，高于当前版本的直接拒绝。
 * 校验失败统一抛出 IllegalArgumentException，调用方应回退到内置布局，避免界面被锁死。
 */
internal fun validateMscs(pack: MscsPackage) {
    validateMscsInternal(pack)
}

/**
 * 读取指定形态的播放器布局。
 *
 * 未声明该形态时（例如只允许平板布局）返回 null；返回对象为深拷贝，调用方修改不会污染清单。
 * 数值字段已裁剪到安全范围，relativeTo 已确认不存在循环挂接。
 */
internal fun mscsLayout(pack: MscsPackage, form: String): JSONObject? {
    val settings = validateMscsInternal(pack)
    if (form !in MSCS_LAYOUT_FORMS) return null
    val layouts = pack.manifest.optJSONObject("layouts") ?: return null
    if (!layouts.has(form) || layouts.isNull(form)) return null
    return when (val value = layouts.get(form)) {
        is JSONObject -> {
            val layout = expandMscsLayout(pack.manifest, value, form)
            if (layout !== value) validateMscsLayout(layout, "布局 $form", settings, pack.assets,
                mscsExtendedScope(pack.manifest, settings, pack.assets))
            deepCopyMscsJson(layout)
        }
        is String -> {
            val path = validateMscsLayoutPath(value)
            val bytes = pack.assets[path] ?: throw IllegalArgumentException("布局文件不存在：$path")
            val parsed = expandMscsLayout(pack.manifest, parseMscsJsonObject(bytes, "布局文件 $path"), form)
            validateMscsLayout(parsed, "布局文件 $path", settings, pack.assets,
                mscsExtendedScope(pack.manifest, settings, pack.assets))
            deepCopyMscsJson(parsed)
        }
        else -> throw IllegalArgumentException("布局 $form 必须是对象或 layouts/xxx.json 路径")
    }
}

/** 内部校验入口：返回已校验的设置与颜色键表，供元素 visibleWhen 引用检查复用。 */
private fun validateMscsInternal(pack: MscsPackage): Map<String, JSONObject> {
    val manifest = pack.manifest
    mscsGuard { migrateMscsManifest(manifest); mscsProgram(pack) }
    mscsGuard { require(manifest.opt("format") == MSCS_FORMAT) { "format 必须为 $MSCS_FORMAT" } }
    mscsGuard { require(MSCS_SAFE_ID.matches(requireMscsString(manifest, "id", "清单"))) { "清单 id 含非法字符或长度超出限制" } }
    mscsGuard { require(requireMscsString(manifest, "name", "清单").isNotBlank()) { "清单 name 不能为空" } }
    for (field in listOf("author", "version", "description", "preview")) {
        if (hasMscsValue(manifest, field)) {
            mscsGuard { require(manifest.get(field) is String) { "清单 $field 必须是字符串" } }
        }
    }
    val settings = mscsGuard(emptyMap()) { validateMscsSettings(manifest, pack.assets) }
    clampMscsLayoutNumber(manifest, "idleAfter", 1000.0, 600_000.0, "清单", null, emptyMap())
    // 颜色表也是布局能引用的键；单独读某一张布局时同样要认识它。
    val known = settings + mscsGuard(emptyMap()) { validateMscsColors(manifest, settings) }
    mscsGuard { validateMscsLayouts(manifest, known, pack.assets) }
    return known
}

/** 检查格式版本；清单没写版本号与格式声明时补齐。 */
private fun migrateMscsManifest(manifest: JSONObject) {
    val version = readMscsSchemaVersion(manifest)
    require(version <= MSCS_SCHEMA_VERSION) {
        "这个播放器需要更新版本的应用（schemaVersion $version，当前最高支持 $MSCS_SCHEMA_VERSION）"
    }
    require(version >= 0) { "MSCS schemaVersion 不能为负数：$version" }
    if (version == 0) {
        if (!manifest.has("format") || manifest.isNull("format")) manifest.put("format", MSCS_FORMAT)
        manifest.put("schemaVersion", 1)
    }
}

private fun readMscsSchemaVersion(manifest: JSONObject): Int {
    if (!manifest.has("schemaVersion")) return 0
    val raw = manifest.get("schemaVersion")
    require(raw is Number) { "schemaVersion 必须是整数" }
    val value = raw.toDouble()
    require(value.isFinite() && value == floor(value)) { "schemaVersion 必须是整数" }
    require(value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble()) {
        "不支持的 MSCS schemaVersion：$raw"
    }
    return value.toInt()
}

/** 判断字段是否存在且不是 JSON null；可选字段显式写 null 等同于未提供。 */
internal fun hasMscsValue(obj: JSONObject, key: String): Boolean = obj.has(key) && !obj.isNull(key)

/** 读取必填字符串字段，缺失或类型错误使用统一的中文错误信息。 */
internal fun requireMscsString(obj: JSONObject, key: String, label: String): String {
    require(hasMscsValue(obj, key)) { "$label 缺少 $key" }
    val value = obj.get(key)
    require(value is String) { "$label.$key 必须是字符串" }
    return value
}

/** 解析包内布局 JSON 文本；大小受限并复用归档层的严格 UTF-8 与严格 JSON 语法校验。 */
internal fun parseMscsJsonObject(bytes: ByteArray, label: String): JSONObject {
    require(bytes.isNotEmpty()) { "$label 为空" }
    require(bytes.size <= MSCS_MAX_LAYOUT_BYTES) { "$label 超过 ${MSCS_MAX_LAYOUT_BYTES} 字节上限" }
    val start = if (
        bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }
    val text = decodeMscsUtf8(bytes, start, bytes.size - start, label)
    try {
        validateStrictJsonObject(text)
    } catch (error: IllegalArgumentException) {
        throw IllegalArgumentException("$label 格式错误：${error.message}", error)
    }
    return try {
        JSONObject(text)
    } catch (error: JSONException) {
        throw IllegalArgumentException("$label 不是有效的 JSON 对象", error)
    }
}

/** 校验 layouts 中引用的布局文件路径，只允许包内 layouts/xxx.json。 */
internal fun validateMscsLayoutPath(path: String): String {
    require(path.length <= MSCS_MAX_ASSET_PATH_LENGTH && MSCS_LAYOUT_PATH.matches(path)) {
        "布局路径无效，必须是包内 layouts/xxx.json：$path"
    }
    return path
}

/** 校验背景图片等资源路径，拒绝绝对路径、协议路径、反斜杠与目录穿越。 */
internal fun validateMscsAssetPath(path: String, label: String): String {
    require(path.isNotBlank() && path.length <= MSCS_MAX_ASSET_PATH_LENGTH) { "$label 资源路径为空或过长" }
    require(!path.startsWith("/") && !path.contains("://")) { "$label 资源路径必须是包内相对路径" }
    val segments = path.split('/')
    require(segments.all { it != "." && it != ".." && MSCS_SAFE_ASSET_SEGMENT.matches(it) }) {
        "$label 资源路径含非法字符：$path"
    }
    return path
}

/** 校验颜色字符串，支持 #RGB/#ARGB/#RRGGBB/#AARRGGBB、0x 前缀、裸十六进制、transparent 以及 @cover.* 封面取色。 */
internal fun validateMscsColor(value: String, label: String): String {
    val text = value.trim().lowercase(Locale.ROOT)
    if (text == "transparent") return value
    if (text.startsWith(MSCS_COVER_PREFIX)) {
        require(parseMscsCoverToken(value) != null) { "$label 不支持的封面取色：$value" }
        return value
    }
    val hex = when {
        text.startsWith("#") -> text.substring(1)
        text.startsWith("0x") -> text.substring(2)
        else -> text
    }
    val validLength = hex.length == 3 || hex.length == 4 || hex.length == 6 || hex.length == 8
    require(validLength && hex.all { it in '0'..'9' || it in 'a'..'f' }) {
        "$label 颜色格式无效：$value"
    }
    return value
}

/**
 * 解析 `$key` / `${key}` 形式的设置绑定，非绑定字符串返回 null。
 * 绑定只作为数据交给渲染层按设置值解析，本模块不执行任何表达式。
 */
internal fun parseMscsSettingBinding(raw: String): String? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("$")) return null
    return if (trimmed.startsWith("\${") && trimmed.endsWith("}")) {
        trimmed.substring(2, trimmed.length - 1).trim()
    } else {
        trimmed.substring(1).trim()
    }
}

/** 提取 visibleWhen 中的设置键，兼容 `!key` 取反与 `$key` 绑定前缀。 */
internal fun parseMscsVisibleWhenKey(raw: String): String {
    var key = raw.trim()
    if (key.startsWith("!")) key = key.substring(1).trim()
    if (key.startsWith("$")) key = key.substring(1).trim()
    return key
}

/** 返回独立副本，避免调用方改写清单内的内联布局对象。 */
internal fun deepCopyMscsJson(source: JSONObject): JSONObject = JSONObject(source.toString())
package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/**
 * 内置“经典”示例方案：纯数据、无资源，覆盖手机竖屏、手机正反横屏、平板竖屏与平板横屏双栏。
 * 元素使用相对锚点与比例坐标，按钮类元素使用 dp 尺寸，便于不同屏比统一缩放。
 */
internal fun classicPreset(): MscsPackage = MscsPackage(
    manifest = classicManifest(),
    assets = emptyMap(),
)

private fun classicManifest(): JSONObject {
    val layouts = JSONObject()
        .put("phonePortrait", phonePortraitLayout())
        .put("phoneLandscape", phoneLandscapeLayout())
        .put("phoneLandscapeReverse", mirrorLayout(phoneLandscapeLayout()))
        .put("tabletPortrait", tabletPortraitLayout())
        .put("tabletLandscape", tabletLandscapeLayout())
    return JSONObject()
        .put("format", "musicone-player")
        .put("schemaVersion", 1)
        .put("id", "classic")
        .put("name", "经典示例")
        .put("author", "MusicOne")
        .put("version", "1.0")
        .put("description", "MusicOne 经典播放页示例方案")
        .put("layouts", layouts)
        .put("settings", classicSettings())
}

private fun classicBackground(): JSONObject = JSONObject()
    .put("type", "gradient")
    .put("color", "#101317")
    .put("endColor", "\$backgroundColor")

private fun classicSettings(): JSONArray = JSONArray()
    .put(JSONObject()
        .put("key", "showCover")
        .put("label", "显示封面")
        .put("type", "switch")
        .put("default", true))
    .put(JSONObject()
        .put("key", "showLyrics")
        .put("label", "显示歌词")
        .put("type", "switch")
        .put("default", true))
    .put(JSONObject()
        .put("key", "backgroundColor")
        .put("label", "渐变底色")
        .put("type", "choice")
        .put("default", "#202830")
        .put("options", JSONArray().put("#202830").put("#442A35").put("#19413D")))
    .put(JSONObject()
        .put("key", "lyricsHeight")
        .put("label", "歌词区域高度比例")
        .put("type", "slider")
        .put("default", 0.16)
        .put("min", 0.10)
        .put("max", 0.20))

/** 手机竖屏：封面居上，标题、歌手与歌词依次向下，底部是进度、时间和播控区。 */
private fun phonePortraitLayout(): JSONObject = layout(
    element("artwork", "artwork", "center", 0.5, 0.28, width = 0.76, height = 0.32, visibleWhen = "showCover"),
    element("title", "title", "topCenter", 0.5, 0.47, width = 0.84, height = 0.05),
    element("artist", "artist", "topCenter", 0.5, 0.53, width = 0.72, height = 0.035),
    element("lyrics", "lyrics", "center", 0.5, 0.68, width = 0.86, height = 0.16, visibleWhen = "showLyrics"),
    element("progress", "progress", "bottomCenter", 0.5, 0.81, width = 0.82, height = 0.012),
    element("time", "time", "bottomCenter", 0.5, 0.845, width = 0.26, height = 0.026),
    element("controls", "controls", "bottomCenter", 0.5, 0.955, width = 0.42, height = 0.075),
    element("playPause", "playPause", "center", 0.5, 0.9175, widthDp = 64, heightDp = 64),
    element("favorite", "favorite", "bottomCenter", 0.14, 0.94, widthDp = 48, heightDp = 48),
    element("queue", "queue", "bottomCenter", 0.86, 0.94, widthDp = 48, heightDp = 48),
    element("menu", "menu", "topRight", 0.96, 0.075, widthDp = 44, heightDp = 44),
    element("settings", "settings", "topRight", 0.82, 0.075, widthDp = 44, heightDp = 44),
)

/** 手机横屏：左侧封面，右侧信息与歌词；反向形态由本布局水平镜像得到。 */
private fun phoneLandscapeLayout(): JSONObject = layout(
    element("artwork", "artwork", "center", 0.22, 0.5, width = 0.25, height = 0.56, visibleWhen = "showCover"),
    element("title", "title", "topLeft", 0.42, 0.16, width = 0.52, height = 0.11),
    element("artist", "artist", "topLeft", 0.42, 0.29, width = 0.40, height = 0.075),
    element("lyrics", "lyrics", "topLeft", 0.42, 0.42, width = 0.52, height = 0.30, visibleWhen = "showLyrics"),
    element("progress", "progress", "bottomLeft", 0.42, 0.80, width = 0.52, height = 0.02),
    element("time", "time", "bottomLeft", 0.42, 0.86, width = 0.14, height = 0.05),
    element("controls", "controls", "bottomCenter", 0.72, 0.96, width = 0.30, height = 0.10),
    element("playPause", "playPause", "center", 0.72, 0.91, widthDp = 56, heightDp = 56),
    element("favorite", "favorite", "bottomCenter", 0.22, 0.94, widthDp = 48, heightDp = 48),
    element("queue", "queue", "bottomRight", 0.96, 0.94, widthDp = 48, heightDp = 48),
    element("menu", "menu", "topRight", 0.96, 0.10, widthDp = 44, heightDp = 44),
    element("settings", "settings", "topRight", 0.89, 0.10, widthDp = 44, heightDp = 44),
)

/** 平板竖屏：沿用竖屏结构，封面与文字区收窄，避免大屏横向拉得过开。 */
private fun tabletPortraitLayout(): JSONObject = layout(
    element("artwork", "artwork", "center", 0.5, 0.27, width = 0.52, height = 0.30, visibleWhen = "showCover"),
    element("title", "title", "topCenter", 0.5, 0.45, width = 0.62, height = 0.045),
    element("artist", "artist", "topCenter", 0.5, 0.51, width = 0.48, height = 0.03),
    element("lyrics", "lyrics", "center", 0.5, 0.665, width = 0.72, height = 0.18, visibleWhen = "showLyrics"),
    element("progress", "progress", "bottomCenter", 0.5, 0.815, width = 0.66, height = 0.012),
    element("time", "time", "bottomCenter", 0.5, 0.85, width = 0.20, height = 0.024),
    element("controls", "controls", "bottomCenter", 0.5, 0.955, width = 0.34, height = 0.07),
    element("playPause", "playPause", "center", 0.5, 0.92, widthDp = 64, heightDp = 64),
    element("favorite", "favorite", "bottomCenter", 0.22, 0.94, widthDp = 48, heightDp = 48),
    element("queue", "queue", "bottomCenter", 0.78, 0.94, widthDp = 48, heightDp = 48),
    element("menu", "menu", "topRight", 0.96, 0.07, widthDp = 44, heightDp = 44),
    element("settings", "settings", "topRight", 0.90, 0.07, widthDp = 44, heightDp = 44),
)

/** 平板横屏双栏：左栏封面与收藏，右栏信息、歌词和播控。 */
private fun tabletLandscapeLayout(): JSONObject = layout(
    element("artwork", "artwork", "center", 0.26, 0.46, width = 0.32, height = 0.58, visibleWhen = "showCover"),
    element("title", "title", "topLeft", 0.50, 0.11, width = 0.42, height = 0.09),
    element("artist", "artist", "topLeft", 0.50, 0.215, width = 0.34, height = 0.06),
    element("lyrics", "lyrics", "topLeft", 0.50, 0.31, width = 0.44, height = 0.34, visibleWhen = "showLyrics"),
    element("progress", "progress", "bottomLeft", 0.50, 0.74, width = 0.44, height = 0.018),
    element("time", "time", "bottomLeft", 0.50, 0.80, width = 0.14, height = 0.045),
    element("controls", "controls", "bottomCenter", 0.72, 0.96, width = 0.32, height = 0.11),
    element("playPause", "playPause", "center", 0.72, 0.905, widthDp = 64, heightDp = 64),
    element("favorite", "favorite", "bottomCenter", 0.18, 0.94, widthDp = 52, heightDp = 52),
    element("queue", "queue", "bottomRight", 0.95, 0.94, widthDp = 52, heightDp = 52),
    element("menu", "menu", "topRight", 0.96, 0.10, widthDp = 44, heightDp = 44),
    element("settings", "settings", "topRight", 0.90, 0.10, widthDp = 44, heightDp = 44),
)

private fun layout(vararg elements: JSONObject): JSONObject = JSONObject()
    .put("background", classicBackground())
    .put("elements", JSONArray().apply { elements.forEach { put(it) } })

private fun element(
    id: String,
    type: String,
    anchor: String,
    x: Double,
    y: Double,
    width: Double? = null,
    height: Double? = null,
    widthDp: Int? = null,
    heightDp: Int? = null,
    dx: Int = 0,
    dy: Int = 0,
    relativeTo: String? = null,
    visibleWhen: String? = null,
): JSONObject {
    val json = JSONObject()
        .put("id", id)
        .put("type", type)
        .put("anchor", anchor)
    relativeTo?.let { json.put("relativeTo", it) }
    json.put("x", x).put("y", y).put("dx", dx).put("dy", dy)
    width?.let { json.put("width", it) }
    height?.let { json.put("height", it) }
    if (type == "lyrics") json.put("height", "\$lyricsHeight")
    widthDp?.let { json.put("widthDp", it) }
    heightDp?.let { json.put("heightDp", it) }
    visibleWhen?.let { json.put("visibleWhen", it) }
    return json
}

/** 横屏反向布局：所有元素沿水平中线镜像，左右锚点与水平偏移同步翻转。 */
private fun mirrorLayout(source: JSONObject): JSONObject {
    val elements = source.getJSONArray("elements")
    val mirrored = JSONArray()
    for (index in 0 until elements.length()) {
        mirrored.put(mirrorElement(elements.getJSONObject(index)))
    }
    return JSONObject()
        .put("background", JSONObject(source.getJSONObject("background").toString()))
        .put("elements", mirrored)
}

private fun mirrorElement(source: JSONObject): JSONObject {
    val sourceAnchor = source.getString("anchor")
    val anchor = when (sourceAnchor) {
        "topLeft" -> "topRight"
        "topRight" -> "topLeft"
        "centerLeft" -> "centerRight"
        "centerRight" -> "centerLeft"
        "bottomLeft" -> "bottomRight"
        "bottomRight" -> "bottomLeft"
        else -> sourceAnchor
    }
    return JSONObject(source.toString())
        .put("anchor", anchor)
        .put("x", 1.0 - source.getDouble("x"))
        .put("dx", -source.optInt("dx", 0))
}

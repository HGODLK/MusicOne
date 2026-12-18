package com.musicone.playerstyle

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import org.json.JSONObject

internal val MSCS_NAV_ACTIONS = setOf("nav:menu", "nav:home", "nav:back", "nav:playing", "nav:select",
    "nav:next", "nav:previous", "nav:shuffle", "nav:lyrics", "nav:seek", "nav:volume", "nav:light")

internal data class MscsMenuItem(val label: String, val action: String, val detail: String = "")
internal data class MscsMenuPage(val title: String, val source: String, val items: List<MscsMenuItem>,
    val split: Boolean, val flow: Boolean, val bindings: Map<String, String>, val sharedArtwork: Boolean = false) {
    // 静态菜单来自包内，首次翻页就能给出完整内容，无须等待曲库线程。
    val staticRows by lazy {
        if (source != "menu") null else MscsMenuRows(title, items.map { MscsMenuRow(it.label, it.detail, it.action) })
    }
}
internal data class MscsViewportSpec(val home: String, val pages: Map<String, MscsMenuPage>, val paper: Color,
    val ink: Color, val accent: Color, val selectedInk: Color, val idleMs: Long, val dimMs: Long, val overlayMs: Long,
    val radius: Float, val rowHeight: Float, val modes: List<String>, val seekSeconds: Int, val slideMs: Int,
    val snapArtwork: Boolean = false)

private val sources = setOf("menu", "artists", "albums", "songs", "queue", "favorites", "playlists", "savedAlbums", "local")
private val buttons = setOf("select", "menu", "previous", "next", "home")
internal fun validateViewport(element: JSONObject, scope: MscsExtendedScope) {
    require(!element.has("artworkTransition") || element.opt("artworkTransition") in listOf("snap", "morph")) {
        "viewport.artworkTransition 只能是 snap 或 morph"
    }
    // 纯脚本画布可以不声明任何菜单。
    if (scope.scripted && !element.has("pages") && !element.has("home")) return
    val pages = requireNotNull(element.optJSONObject("pages")) { "普通视口必须声明 pages，纯画布需要启用脚本" }
    val home = element.optString("home")
    require(pages.length() in 1..32 && pages.has(home)) { "viewport.home 必须指向已有页面" }
    fun checkAction(raw: String) {
        val action = requireNotNull(parseMscsAction(raw)) { "菜单操作无效 $raw" }
        require(action.state == null || action.state in scope.switches)
        if (raw.startsWith("push:")) require(pages.has(raw.substringAfter(':'))) { "找不到菜单页 $raw" }
    }
    pages.keys().forEach { id ->
        val page = pages.getJSONObject(id)
        require(id.matches(MscsName) && page.getString("title").length in 1..80)
        val source = page.optString("source", "menu")
        require(source in sources) { "未知列表来源 $source" }
        if (page.has("sharedArtwork")) {
            require(page.get("sharedArtwork") is Boolean)
            require(!page.getBoolean("sharedArtwork") ||
                source == "menu" && page.optBoolean("split") && !page.optBoolean("coverFlow")) {
                "共享封面仅用于静态分栏菜单"
            }
        }
        if (source == "menu") {
            val items = page.getJSONArray("items")
            require(items.length() in 1..100)
            repeat(items.length()) {
                val row = items.getJSONObject(it)
                require(row.getString("label").length in 1..80 && row.optString("detail").length <= 500)
                checkAction(row.getString("action"))
            }
        }
        page.optJSONObject("bindings")?.let { obj ->
            obj.keys().forEach { require(it in buttons); checkAction(obj.getString(it)) }
        }
    }
    element.optJSONArray("modes")?.let { modes ->
        require(modes.length() in 1..4)
        repeat(modes.length()) { require(modes.getString(it) in setOf("seek", "lyrics", "volume", "playing")) }
    }
    for (key in listOf("paper", "ink", "accent", "selectedInk")) if (element.has(key))
        validateMscsColorField(element, key, "viewport", scope.settings)
    for (key in listOf("idleMs", "dimMs", "overlayMs", "radius", "rowHeight", "seekSeconds", "slideMs")) {
        val value = element.opt(key) ?: continue
        require(value is Number || value is String && parseMscsSettingBinding(value) in scope.settings)
    }
}

internal fun parseViewport(element: JSONObject, values: Map<String, Any>): MscsViewportSpec {
    val raw = element.optJSONObject("pages") ?: JSONObject()
    val pages = raw.keys().asSequence().associateWith { id ->
        val page = raw.getJSONObject(id)
        val items = page.optJSONArray("items")
        val bindings = page.optJSONObject("bindings")
        MscsMenuPage(page.getString("title"), page.optString("source", "menu"),
            List(if (page.optString("source", "menu") == "menu") items!!.length() else 0) {
                val item = items!!.getJSONObject(it)
                MscsMenuItem(item.getString("label"), item.getString("action"), item.optString("detail"))
            }, page.optBoolean("split"), page.optBoolean("coverFlow"),
            bindings?.keys()?.asSequence()?.associateWith { bindings.getString(it) }.orEmpty(), page.optBoolean("sharedArtwork"))
    }
    fun color(name: String, fallback: Color) = parseMscsColor(element.opt(name), values) ?: fallback
    fun number(name: String, fallback: Int) = resolveMscsFloat(element.opt(name), values)?.toInt() ?: fallback
    fun timer(name: String) = number(name, 0).toLong().let { if (it <= 0) 0 else it.coerceIn(1000, 600000) }
    val modes = element.optJSONArray("modes")
    return MscsViewportSpec(element.optString("home"), pages, color("paper", Color.White), color("ink", Color.Black),
        color("accent", Color(0xff1887da)), color("selectedInk", Color.White), timer("idleMs"), timer("dimMs"),
        number("overlayMs", 1800).toLong().coerceIn(300, 30000), number("radius", 4).coerceIn(0, 100).toFloat(),
        number("rowHeight", 30).coerceIn(20, 96).toFloat(),
        modes?.let { List(it.length()) { index -> it.getString(index) } } ?: listOf("seek", "lyrics", "playing"),
        number("seekSeconds", 5).coerceIn(1, 600), number("slideMs", 240).coerceIn(0, 1200),
        element.optString("artworkTransition") == "snap")
}

/** 栈里只存页面标识和游标，不缓存账号、曲目或音源对象。 */
internal class MscsMenuFrame(val id: String, val key: String? = null) {
    // 只缓存绘制结果，开合期间无需保持脚本进程运行。
    var lastDrawing: List<ScriptMark> = emptyList()
    var cursor by mutableIntStateOf(0)
    var first by mutableIntStateOf(0)
}

@Stable
internal class MscsNavigation {
    var stack by mutableStateOf(emptyList<MscsMenuFrame>())
        private set
    val top get() = stack.lastOrNull()
    var mode by mutableStateOf("playing")
    var dimmed by mutableStateOf(false)
    var touches by mutableIntStateOf(0)
    var count by mutableIntStateOf(0)
    var dispatch: (String) -> Unit = {}
    var seekTarget: Long? = null
    var seekTrack: String? = null
    fun signal(key: String): Float? = when (key) {
        "@nav.index" -> (top?.cursor ?: -1).toFloat()
        "@nav.depth" -> stack.size.toFloat()
        "@nav.count" -> count.toFloat()
        else -> null
    }
    fun touch() { touches++; dimmed = false }
    fun show(value: String) {
        mode = value
        if (value != "seek") seekTarget = null
    }
    fun push(id: String, key: String? = null) {
        if (stack.size >= 24) return
        show("playing")
        stack = stack + MscsMenuFrame(id, key)
    }
    fun home(id: String) { show("playing"); stack = listOf(MscsMenuFrame(id)) }
    fun back() {
        if (top != null) stack = stack.dropLast(1)
        show("playing")
    }
    fun playing() { stack = emptyList(); count = 0; show("playing") }
    fun close(retain: Boolean) {
        touch()
        if (!retain) playing()
        if (mode in setOf("volume", "seek")) show("playing")
    }
}

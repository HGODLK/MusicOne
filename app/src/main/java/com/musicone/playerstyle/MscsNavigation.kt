package com.musicone.playerstyle

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import org.json.JSONObject

internal val MSCS_NAV_ACTIONS = setOf("nav:menu", "nav:home", "nav:back", "nav:playing", "nav:select",
    "nav:next", "nav:previous", "nav:shuffle", "nav:lyrics", "nav:seek", "nav:volume", "nav:light")

internal data class MscsMenuItem(val label: String, val action: String, val detail: String = "")

/** 视口内的一块区域：中心坐标与宽高都以视口为 1。 */
internal data class MscsPaneRect(val x: Float, val y: Float, val width: Float, val height: Float)

/** 列表区：rows 为逐行列表，carousel 为横向倾斜的封面卡片；参数全部由作品决定，宿主只给默认值。 */
internal data class MscsMenuList(val rect: MscsPaneRect? = null, val carousel: Boolean = false,
    val tilt: Float = 61f, val spacing: Float = .29f, val shrink: Float = .18f, val background: Color? = null)

/** 选中项预览区：显示选中项封面、名称和说明。cover 为假时只留文字，供共享封面落位。 */
internal data class MscsMenuPreview(val rect: MscsPaneRect? = null, val cover: Boolean = true, val tilt: Float = -16f)

internal data class MscsMenuPage(val title: String, val source: String, val items: List<MscsMenuItem>,
    val list: MscsMenuList = MscsMenuList(), val preview: MscsMenuPreview? = null,
    val bindings: Map<String, String> = emptyMap(),
    /** 正在播放的封面在本页的落位；为空时封面留在原处。 */
    val artworkSlot: MscsPaneRect? = null, val header: Boolean = true) {
    val split get() = preview != null
    val flow get() = list.carousel
    val sharedArtwork get() = artworkSlot != null
    /** 列表或预览给了区域时按区域摆放，否则沿用上下排列的默认版式。 */
    val placed get() = list.rect != null || preview?.rect != null
    // 静态菜单来自包内，首次翻页就能给出完整内容，无须等待曲库线程。
    val staticRows by lazy {
        if (source != "menu") null else MscsMenuRows(title, items.map { MscsMenuRow(it.label, it.detail, it.action) })
    }
}
internal data class MscsViewportSpec(val home: String, val pages: Map<String, MscsMenuPage>, val paper: Color,
    val ink: Color, val accent: Color, val selectedInk: Color, val idleMs: Long, val dimMs: Long, val overlayMs: Long,
    val radius: Float, val rowHeight: Float, val modes: List<String>, val seekSeconds: Int, val slideMs: Int,
    val snapArtwork: Boolean = false,
    /** 没有打开菜单时，按当前显示模式重映射 select/menu/home/next/previous。 */
    val modeBindings: Map<String, Map<String, String>> = emptyMap())

/** 旧版 sharedArtwork 的固定落位，只用于兼容已发布的作品，新作品用 artworkSlot 自己写。 */
private val LEGACY_ARTWORK_SLOT = MscsPaneRect(.785f, .412f, .30f, .41f)

private val sources = setOf("menu", "artists", "albums", "songs", "queue", "favorites", "playlists", "savedAlbums", "local")
private val buttons = setOf("select", "menu", "previous", "next", "home")
private val displayModes = setOf("seek", "lyrics", "volume", "playing")

private fun validatePane(obj: JSONObject, label: String) {
    for (key in listOf("x", "y")) obj.opt(key)?.let { require(it is Number && it.toDouble() in -0.5..1.5) { "$label.$key 需要 -0.5～1.5" } }
    for (key in listOf("width", "height")) obj.opt(key)?.let { require(it is Number && it.toDouble() in 0.02..1.5) { "$label.$key 需要 0.02～1.5" } }
}

private fun parsePane(obj: JSONObject?): MscsPaneRect? = obj?.takeIf { it.has("x") || it.has("y") || it.has("width") || it.has("height") }?.let {
    MscsPaneRect(it.optDouble("x", .5).toFloat(), it.optDouble("y", .5).toFloat(),
        it.optDouble("width", 1.0).toFloat(), it.optDouble("height", 1.0).toFloat())
}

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
    fun checkBindings(obj: JSONObject) = obj.keys().forEach { require(it in buttons) { "未知按键 $it" }; checkAction(obj.getString(it)) }
    pages.keys().forEach { id ->
        val page = pages.getJSONObject(id)
        require(id.matches(MscsName) && page.getString("title").length in 1..80)
        val source = page.optString("source", "menu")
        require(source in sources) { "未知列表来源 $source" }
        val list = page.opt("list")
        if (list != null) {
            require(list is JSONObject) { "$id.list 必须是对象" }
            validatePane(list, "$id.list")
            require(list.optString("layout", "rows") in setOf("rows", "carousel")) { "$id.list.layout 只能是 rows 或 carousel" }
            for (key in listOf("tilt", "spacing", "shrink")) list.opt(key)?.let { require(it is Number) { "$id.list.$key 需要数字" } }
            if (list.has("background")) validateMscsColorField(list, "background", "$id.list", scope.settings)
        }
        val preview = page.opt("preview")
        if (preview != null) {
            require(preview is Boolean || preview is JSONObject) { "$id.preview 需要布尔值或对象" }
            if (preview is JSONObject) {
                validatePane(preview, "$id.preview")
                preview.opt("cover")?.let { require(it is Boolean) { "$id.preview.cover 需要布尔值" } }
                preview.opt("tilt")?.let { require(it is Number) { "$id.preview.tilt 需要数字" } }
            }
        }
        page.opt("header")?.let { require(it is Boolean) { "$id.header 需要布尔值" } }
        val carousel = page.optBoolean("coverFlow") || (list as? JSONObject)?.optString("layout") == "carousel"
        if (page.has("artworkSlot")) {
            val slot = page.opt("artworkSlot")
            require(slot is JSONObject) { "$id.artworkSlot 必须是对象" }
            validatePane(slot, "$id.artworkSlot")
            require(!carousel) { "$id.artworkSlot 不能与封面卡片列表同用" }
        }
        if (page.has("sharedArtwork")) {
            require(page.get("sharedArtwork") is Boolean)
            require(!page.getBoolean("sharedArtwork") || !carousel) { "共享封面不能与封面卡片列表同用" }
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
        page.optJSONObject("bindings")?.let(::checkBindings)
    }
    element.optJSONObject("modeBindings")?.let { modes ->
        modes.keys().forEach { mode ->
            require(mode in displayModes) { "modeBindings 只支持 ${displayModes.joinToString()}" }
            checkBindings(modes.getJSONObject(mode))
        }
    }
    element.optJSONArray("modes")?.let { modes ->
        require(modes.length() in 1..4)
        repeat(modes.length()) { require(modes.getString(it) in displayModes) }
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
    fun color(obj: JSONObject, name: String, fallback: Color?) = parseMscsColor(obj.opt(name), values) ?: fallback
    val pages = raw.keys().asSequence().associateWith { id ->
        val page = raw.getJSONObject(id)
        val source = page.optString("source", "menu")
        val items = page.optJSONArray("items")
        val bindings = page.optJSONObject("bindings")
        val listJson = page.optJSONObject("list")
        // 旧字段在这里翻译成通用区域：coverFlow → 封面卡片列表，split → 默认预览栏，sharedArtwork → 旧版固定落位。
        val list = MscsMenuList(parsePane(listJson),
            listJson?.optString("layout") == "carousel" || page.optBoolean("coverFlow"),
            listJson?.optDouble("tilt", 61.0)?.toFloat()?.coerceIn(0f, 89f) ?: 61f,
            listJson?.optDouble("spacing", .29)?.toFloat()?.coerceIn(0f, 2f) ?: .29f,
            listJson?.optDouble("shrink", .18)?.toFloat()?.coerceIn(0f, .9f) ?: .18f,
            listJson?.let { color(it, "background", null) })
        val slot = parsePane(page.optJSONObject("artworkSlot"))
            ?: LEGACY_ARTWORK_SLOT.takeIf { page.optBoolean("sharedArtwork") && !list.carousel }
        val previewRaw = page.opt("preview")
        val preview = when {
            previewRaw is JSONObject -> MscsMenuPreview(parsePane(previewRaw),
                previewRaw.optBoolean("cover", slot == null), previewRaw.optDouble("tilt", -16.0).toFloat().coerceIn(-89f, 89f))
            previewRaw == true || previewRaw == null && page.optBoolean("split") -> MscsMenuPreview(cover = slot == null)
            else -> null
        }
        MscsMenuPage(page.getString("title"), source,
            List(if (source == "menu") items!!.length() else 0) {
                val item = items!!.getJSONObject(it)
                MscsMenuItem(item.getString("label"), item.getString("action"), item.optString("detail"))
            }, list, preview,
            bindings?.keys()?.asSequence()?.associateWith { bindings.getString(it) }.orEmpty(), slot,
            page.optBoolean("header", true))
    }
    fun number(name: String, fallback: Int) = resolveMscsFloat(element.opt(name), values)?.toInt() ?: fallback
    fun timer(name: String) = number(name, 0).toLong().let { if (it <= 0) 0 else it.coerceIn(1000, 600000) }
    val modes = element.optJSONArray("modes")
    val modeBindings = element.optJSONObject("modeBindings")?.let { obj ->
        obj.keys().asSequence().associateWith { mode ->
            val keys = obj.getJSONObject(mode)
            keys.keys().asSequence().associateWith { keys.getString(it) }
        }
    }.orEmpty()
    return MscsViewportSpec(element.optString("home"), pages, color(element, "paper", Color.White)!!,
        color(element, "ink", Color.Black)!!, color(element, "accent", Color(0xff1887da))!!,
        color(element, "selectedInk", Color.White)!!, timer("idleMs"), timer("dimMs"),
        number("overlayMs", 1800).toLong().coerceIn(300, 30000), number("radius", 4).coerceIn(0, 100).toFloat(),
        number("rowHeight", 30).coerceIn(20, 96).toFloat(),
        modes?.let { List(it.length()) { index -> it.getString(index) } } ?: listOf("seek", "lyrics", "playing"),
        number("seekSeconds", 5).coerceIn(1, 600), number("slideMs", 240).coerceIn(0, 1200),
        element.optString("artworkTransition") == "snap", modeBindings)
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

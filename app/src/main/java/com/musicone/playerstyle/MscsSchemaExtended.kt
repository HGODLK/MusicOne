package com.musicone.playerstyle

import com.musicone.isSupportedFontHeader
import org.json.JSONArray
import org.json.JSONObject

/** 布局的元素上限，含分组和队列模板里的子元素；频谱柱这类装饰需要的数量较多。 */
internal const val MSCS_MAX_ELEMENT_COUNT = 160
internal const val MSCS_MAX_BACKGROUND_LAYERS = 8
internal const val MSCS_MAX_MOTIONS = 16
internal const val MSCS_MAX_KEYFRAMES = 32
internal const val MSCS_MAX_PAGE_STATES = 16
internal const val MSCS_MAX_QUEUE_ITEMS = 50
/** 中日韩字体单个常在 10～20 MB，因此字体单独放宽。 */
internal const val MSCS_MAX_FONT_BYTES = 64L * 1024L * 1024L

internal val MSCS_FITS = listOf("cover", "contain", "fill")
internal val MSCS_SHAPES = listOf("rect", "circle", "line", "ring")
internal val MSCS_GRADIENTS = listOf("linear", "radial", "sweep")
internal val MSCS_TRACK_TRANSITIONS = listOf("fade", "slide", "flip", "scale", "none")
internal val MSCS_AUDIO_SOURCES = listOf("level", "bass", "mid", "treble", "left", "right", "beat", "peak")
internal const val MSCS_AUDIO_BANDS = 32
/** 引用当前封面的图片写法。 */
internal const val MSCS_COVER_ASSET = "@cover"

/** 元素上的其余数值字段。 */
internal val MSCS_EXTENDED_NUMBERS = linkedMapOf(
    "rotate" to -3600.0..3600.0, "scale" to -10.0..10.0, "scaleX" to -10.0..10.0, "scaleY" to -10.0..10.0)
/** style 里的其余数值字段。 */
internal val MSCS_EXTENDED_STYLE_NUMBERS = linkedMapOf(
    "shadow" to 0.0..64.0, "shadowX" to -64.0..64.0, "shadowY" to -64.0..64.0, "border" to 0.0..24.0,
    "fadeLeft" to 0.0..1.0, "fadeTop" to 0.0..1.0, "fadeRight" to 0.0..1.0, "fadeBottom" to 0.0..1.0,
    "lines" to 0.0..9.0, "position" to 0.0..1.0, "activeScale" to 1.0..2.0, "translationSize" to 8.0..64.0, "farOpacity" to 0.0..1.0, "wordSoftEdge" to 0.0..48.0,
    "activeFontWeight" to 100.0..900.0, "letterSpacing" to -4.0..32.0,
    "startAngle" to -360.0..360.0, "sweepAngle" to 10.0..360.0, "thumbSize" to 4.0..96.0,
    "thumbOpacity" to 0.0..1.0, "trackOpacity" to 0.0..1.0, "playedOpacity" to 0.0..1.0,
    "maxLines" to 1.0..50.0, "gradientAngle" to -360.0..360.0)
internal val MSCS_EXTENDED_STYLE_COLORS = listOf("shadowColor", "borderColor", "translationColor", "playedColor", "tint", "glowColor")
internal val MSCS_EXTENDED_STYLE_FLAGS = listOf("marquee", "farBlur", "touch", "vertical", "clip", "inverted")
internal val MSCS_EXTENDED_STYLE_IMAGES = listOf("mask", "icon", "activeIcon", "shuffleIcon", "repeatOneIcon", "thumb")

/** 校验一个布局时共用的上下文；元素数量跨分组累计。 */
internal class MscsExtendedScope(val settings: Map<String, JSONObject>, val states: Set<String>,
    val assets: Map<String, ByteArray>, val switches: Set<String> = emptySet(), val version: Int = 1,
    val defaultOnly: Boolean = false, val scripted: Boolean = false, val croissant: Boolean = false) {
    var elements = 0
    var dynamicDrawWork = 0
    private val checkedImages = HashSet<String>()
    val checkedVideos = HashSet<String>()

    fun asset(path: String, label: String): ByteArray {
        validateMscsAssetPath(path, label)
        return assets[path] ?: throw IllegalArgumentException("$label 引用的文件不存在：$path")
    }

    /** 图片字段：包内路径、@cover，或绑定到 image 类型的设置。 */
    fun image(raw: String, label: String) {
        if (raw == MSCS_COVER_ASSET) return
        val binding = parseMscsSettingBinding(raw)
        if (binding != null) {
            require(settings[binding]?.optString("type") == "image") { "$label 绑定的设置必须是 image 类型：$raw" }
            return
        }
        val bytes = asset(raw, label)
        if (checkedImages.add(raw)) validateMscsImage(bytes, "$label 图片 $raw")
    }

    fun font(path: String, label: String) =
        require(isSupportedFontHeader(asset(path, label))) { "$label 不是受支持的 TTF／OTF 字体：$path" }

    fun condition(raw: String, label: String) {
        val terms = mscsConditionTerms(raw)
        require(terms.isNotEmpty() && terms.all { it.removePrefix("!") in states }) { "$label 引用了未定义的状态：$raw" }
    }
}

/** 布局文件和图片用小上限，字体和视频单独放宽。 */
internal fun mscsAssetByteLimit(path: String): Long =
    when {
        path.endsWith(".ttf", true) || path.endsWith(".otf", true) -> MSCS_MAX_FONT_BYTES
        path.isMscsVideo() -> MSCS_MAX_VIDEO_BYTES
        else -> MSCS_MAX_ASSET_BYTES
    }

internal fun parseMscsStateDefinitions(manifest: JSONObject): List<MscsStateDefinition> {
    val raw = manifest.optJSONArray("states") ?: return emptyList()
    return (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }.map {
        MscsStateDefinition(it.optString("key"), it.optBoolean("default", false), it.optBoolean("remember", false))
    }
}

internal fun mscsExtendedScope(manifest: JSONObject, settings: Map<String, JSONObject>,
    assets: Map<String, ByteArray>): MscsExtendedScope {
    val keys = LinkedHashSet<String>()
    if (hasMscsValue(manifest, "states")) mscsGuard {
        val raw = manifest.get("states")
        require(raw is JSONArray && raw.length() <= MSCS_MAX_PAGE_STATES) { "states 必须是最多 $MSCS_MAX_PAGE_STATES 项的数组" }
        for (index in 0 until raw.length()) {
            val item = raw.opt(index)
            mscsGuard {
                require(item is JSONObject) { "states[$index] 必须是对象" }
                val key = requireMscsString(item, "key", "states[$index]")
                require(MSCS_SAFE_ID.matches(key)) { "states[$index].key 含非法字符或长度超出限制" }
                require(key == "lyrics" || key !in MSCS_HOST_STATES) { "states[$index].key 由宿主提供，不能重新定义：$key" }
                require(keys.add(key)) { "状态重复：$key" }
                for (flag in listOf("default", "remember")) if (hasMscsValue(item, flag))
                    require(item.get(flag) is Boolean) { "states[$index].$flag 必须是布尔值" }
            }
        }
    }
    return MscsExtendedScope(settings, keys + MSCS_HOST_STATES + MSCS_HOST_FLAGS, assets, keys + "lyrics", manifest.optInt("schemaVersion", 1),
        manifest.optString("capability") == "default",
        manifest.optString("capability") == "croissant" && manifest.has("runtime"),
        manifest.optString("capability") == "croissant")
}

/** 新增设置类型：颜色存 #RRGGBB，图片存用户选中的文件，默认值可以是包内图片。 */
internal fun normalizeMscsExtendedSetting(item: JSONObject, type: String, label: String, assets: Map<String, ByteArray>) {
    if (type == "color") {
        require(hasMscsValue(item, "default")) { "$label 缺少 default" }
        validateMscsColorField(item, "default", label, emptyMap())
    } else if (hasMscsValue(item, "default")) {
        MscsExtendedScope(emptyMap(), emptySet(), assets).image(requireMscsString(item, "default", label), "$label.default")
    }
}

/** partial 为 true 时校验状态覆盖：不补默认值，也不能改类型、手势和动画。 */
internal fun validateMscsExtendedElement(element: JSONObject, label: String, scope: MscsExtendedScope, partial: Boolean = false,
    /** 校验状态覆盖时，元素本来的类型。 */
    stackType: String? = null) {
    val settings = scope.settings
    val type = element.optString("type")
    if (element.has("sharedId")) require(!partial && scope.croissant && scope.version == 2 &&
        MSCS_SAFE_ID.matches(element.getString("sharedId"))) { "$label.sharedId 需要可颂 V2 的固定标识" }
    mscsGuard { validateStageFields(element, scope, if (partial) stackType ?: type else type) }
    MSCS_EXTENDED_NUMBERS.forEach { (key, range) ->
        clampMscsLayoutNumber(element, key, range.start, range.endInclusive, label, null, settings)
    }
    if (hasMscsValue(element, "pivot")) mscsGuard {
        val pivot = element.get("pivot")
        require(pivot is JSONArray && pivot.length() == 2 && (0..1).all { pivot.opt(it) is Number }) { "$label.pivot 必须是两个数字" }
    }
    if (hasMscsValue(element, "fixedOrientation")) require(element.get("fixedOrientation") is Boolean) {
        "$label.fixedOrientation 必须是 true 或 false" }
    if ((stackType ?: type) == "video" && (!partial || hasMscsValue(element, "asset"))) mscsGuard {
        scope.video(requireMscsString(element, "asset", label), "$label.asset")
    } else if (hasMscsValue(element, "asset")) mscsGuard { scope.image(requireMscsString(element, "asset", label), "$label.asset") }
    if (hasMscsValue(element, "text")) mscsGuard {
        val text = requireMscsString(element, "text", label)
        require(text.length <= 500) { "$label.text 过长" }
        validateMscsTimeFormats(text, "$label.text")
    }
    mscsGuard { normalizeMscsFlowFields(element, label, stackType ?: type, settings, partial) }
    choice(element, "fit", MSCS_FITS, label)
    choice(element, "shape", MSCS_SHAPES, label)
    if (hasMscsValue(element, "style")) (element.get("style") as? JSONObject)?.let { validateExtendedStyle(it, "$label.style", scope) }
    if (partial) {
        for (key in listOf("id", "type", "states", "animate", "bind", "wordBind", "elements", "item", "relativeTo", "drag", "gestures", "draw", "pages", "fixedOrientation") + MscsGesture.entries.map { it.field })
            mscsGuard { require(!hasMscsValue(element, key)) { "$label 不能覆盖 $key" } }
        validateMscsTiming(element, label)
        val exclusive = listOf("duration", "delay", "curve")
        validateMscsSpring(element, label, exclusive)
        validateMscsLeave(element, label, exclusive + MSCS_SPRING_NUMBERS.keys) { leave, name ->
            validateMscsTiming(leave, name)
            validateMscsSpring(leave, name, exclusive)
        }
        mscsGuard { if (hasMscsValue(element, "visible")) require(element.get("visible") is Boolean) { "$label.visible 必须是布尔值" } }
        return
    }
    mscsGuard { if (hasMscsValue(element, "visible")) require(element.get("visible") is Boolean) { "$label.visible 必须是布尔值" } }
    mscsGuard { validateMscsInteraction(element, type, scope, label) }
    scope.elements++
    mscsGuard { validateMscsDrag(element, label, scope) }
    mscsGuard { require(scope.elements <= MSCS_MAX_ELEMENT_COUNT) { "$label 元素总数超过上限 $MSCS_MAX_ELEMENT_COUNT" } }
    when (type) {
        "image" -> mscsGuard { require(hasMscsValue(element, "asset")) { "$label 缺少 asset" } }
        "text" -> mscsGuard { require(hasMscsValue(element, "text")) { "$label 缺少 text" } }
    }
    for (gesture in MscsGesture.entries) {
        val raw = element.opt(gesture.field)?.takeIf { it != JSONObject.NULL } ?: continue
        mscsGuard {
            require(type != "playPause" && type != "controls") {
                "$label 不能声明 ${gesture.field}：播放键的功能固定；上一首、下一首、播放模式请用单独的元素" }
            require(type !in setOf("progress", "volume") || gesture != MscsGesture.SWIPE_LEFT && gesture != MscsGesture.SWIPE_RIGHT) {
                "$label 不能声明 ${gesture.field}：${if (type == "volume") "音量条" else "进度条"}上的滑动固定用来调${if (type == "volume") "音量" else "进度"}" }
            val actions = strings(raw, "$label.${gesture.field}", 8)
            actions.forEach { text ->
                val action = requireNotNull(parseMscsAction(text)) { "$label.${gesture.field} 不支持的操作：$text" }
                action.state?.let { state -> require(state in scope.switches) {
                    "$label.${gesture.field} 不能切换这个状态：$state" } }
            }
        }
    }
    if (hasMscsValue(element, "states")) mscsGuard {
        val states = element.get("states")
        require(states is JSONObject) { "$label.states 必须是对象" }
        states.keys().asSequence().toList().forEach { condition ->
            mscsGuard {
                scope.condition(condition, "$label.states")
                val change = states.opt(condition)
                require(change is JSONObject) { "$label.states.$condition 必须是对象" }
                normalizeMscsGeometry(change, "$label.states.$condition", settings, defaults = false)
                validateMscsExtendedElement(change, "$label.states.$condition", scope, partial = true, stackType = type)
            }
        }
    }
    validateMscsMotions(element, label, scope)
    mscsGuard { when (type) {
        "viewport" -> {
            require(scope.version >= 2) { "$label.viewport 需要 schemaVersion 2" }
            validateViewport(element, scope)
        }
        "group" -> validateChildren(element, label, scope)
        MSCS_STACK -> validateMscsStackChildren(element, label, scope)
        "queueList" -> {
            require(element.opt("item") is JSONObject) { "$label 缺少 item" }
            val item = element.getJSONObject("item")
            clampMscsLayoutNumber(item, "heightDp", 16.0, MSCS_MAX_SIZE_DP, "$label.item", 64.0, settings)
            clampMscsLayoutNumber(item, "widthDp", 16.0, MSCS_MAX_SIZE_DP, "$label.item", null, settings)
            clampMscsLayoutNumber(item, "gap", 0.0, 200.0, "$label.item", 0.0, settings)
            clampMscsLayoutNumber(element, "count", 1.0, MSCS_MAX_QUEUE_ITEMS.toDouble(), label, MSCS_MAX_QUEUE_ITEMS.toDouble(), settings)
            choice(element, "direction", if (scope.croissant && scope.version == 2) listOf("vertical", "horizontal", "ring", "stack", "grid") else listOf("vertical", "horizontal", "ring", "stack"), label)
            if (element.optString("direction") == "grid") require(element.optInt("columns", 2) in 1..12) { "$label.columns 需要 1～12 列" }
            choice(element, "start", listOf("next", "current", "previous", "all"), label)
            validateChildren(item, "$label.item", scope, allowed = setOf("artwork", "title", "artist", "text", "image", "shape", MSCS_STACK))
        }
    } }
}

private fun validateChildren(owner: JSONObject, label: String, scope: MscsExtendedScope, allowed: Set<String>? = null) {
    val children = owner.opt("elements")
    require(children is JSONArray && children.length() > 0) { "$label.elements 必须是非空数组" }
    val ids = HashSet<String>()
    for (index in 0 until children.length()) {
        val child = children.opt(index)
        val name = "$label.elements[$index]"
        mscsGuard {
            require(child is JSONObject) { "$name 必须是对象" }
            normalizeMscsElement(child, name, scope.settings, scope)
        }
    }
    for ((child, _) in mscsFlattenStacks(children)) {
        val type = child.getString("type")
        // 可颂分组按父容器测量；列表仍使用受限的条目模板。
        mscsGuard {
            require(type != "queueList" && (type != "group" || scope.croissant && scope.version == 2 && allowed == null && label.split(".elements[").size <= 5)) { "$label 的 ${child.getString("id")}：分组里不能再放 $type" }
            if (allowed != null) require(type in allowed) { "$label 的 ${child.getString("id")}：队列模板里不能放 $type" }
            require(ids.add(child.getString("id"))) { "$label 元素 id 重复：${child.getString("id")}" }
        }
    }
    mscsGuard { checkMscsStacks(children, label, grouped = true) }
    mscsGuard { checkMscsRelations(children, ids, label) }
}

private fun validateExtendedStyle(style: JSONObject, label: String, scope: MscsExtendedScope) {
    MSCS_EXTENDED_STYLE_NUMBERS.forEach { (key, range) ->
        clampMscsLayoutNumber(style, key, range.start, range.endInclusive, label, null, scope.settings)
    }
    for (key in MSCS_EXTENDED_STYLE_COLORS) if (hasMscsValue(style, key)) validateMscsColorField(style, key, label, scope.settings)
    for (key in MSCS_EXTENDED_STYLE_FLAGS) validateMscsFlag(style, key, label, scope.settings)
    validateMscsOverscroll(style, label, scope.settings)
    for (key in MSCS_EXTENDED_STYLE_IMAGES) if (hasMscsValue(style, key)) mscsGuard { scope.image(requireMscsString(style, key, label), "$label.$key") }
    if (hasMscsValue(style, "font")) mscsGuard { scope.font(requireMscsString(style, "font", label), "$label.font") }
    choice(style, "progress", listOf("line", "ring", "vertical"), label)
    choice(style, "entrance", listOf("auto", "native", "none"), label)
    choice(style, "transition", MSCS_TRACK_TRANSITIONS, label)
    clampMscsLayoutNumber(style, "transitionMs", 0.0, 3000.0, label, null, scope.settings)
    validateMscsFlag(style, "swipe", label, scope.settings)
    validateMscsFlag(style, "automix", label, scope.settings)
    validateMscsFlag(style, "neighborsAtRest", label, scope.settings)
    clampMscsLayoutNumber(style, "neighborScale", .1, 1.5, label, null, scope.settings)
    clampMscsLayoutNumber(style, "neighborOpacity", 0.0, 1.0, label, null, scope.settings)
    clampMscsLayoutNumber(style, "neighborGap", -500.0, 500.0, label, null, scope.settings)
    for (key in listOf("neighborsBefore", "neighborsAfter"))
        clampMscsLayoutNumber(style, key, 0.0, MSCS_MAX_COVER_NEIGHBORS.toDouble(), label, null, scope.settings)
    mscsGuard { validateGradient(style, label, scope) }
}

internal fun validateGradient(owner: JSONObject, label: String, scope: MscsExtendedScope) {
    choice(owner, "gradient", MSCS_GRADIENTS, label)
    if (!hasMscsValue(owner, "colors")) return
    val colors = owner.get("colors")
    require(colors is JSONArray && colors.length() in 2..8) { "$label.colors 必须是 2～8 个颜色" }
    for (index in 0 until colors.length())
        validateMscsColorField(JSONObject().put("colors", colors.get(index)), "colors", label, scope.settings)
    if (hasMscsValue(owner, "stops")) {
        val stops = owner.get("stops")
        require(stops is JSONArray && stops.length() == colors.length()) { "$label.stops 数量必须与 colors 一致" }
        val values = (0 until stops.length()).map { (stops.opt(it) as? Number)?.toDouble() ?: Double.NaN }
        require(values.all { it in 0.0..1.0 } && values.zipWithNext().all { (a, b) -> a <= b }) { "$label.stops 必须是 0～1 之间从小到大的数字" }
    }
}

private fun validateMscsMotions(element: JSONObject, label: String, scope: MscsExtendedScope) {
    if (hasMscsValue(element, "animate")) mscsGuard {
        val motions = element.get("animate")
        require(motions is JSONArray && motions.length() <= MSCS_MAX_MOTIONS) { "$label.animate 必须是最多 $MSCS_MAX_MOTIONS 项的数组" }
        for (index in 0 until motions.length()) {
            val motion = motions.opt(index)
            val name = "$label.animate[$index]"
            mscsGuard {
                require(motion is JSONObject) { "$name 必须是对象" }
                val trigger = requireMscsString(motion, "when", name)
                if (trigger !in MSCS_MOTION_EVENTS && trigger != "always") scope.condition(trigger, "$name.when")
                val property = requireMscsString(motion, "property", name)
                require(MscsProperty.of(property) != null) { "$name.property 不支持：$property，可用：$MSCS_PROPERTY_NAMES" }
                for (key in listOf("from", "to")) clampMscsLayoutNumber(motion, key, -10_000.0, 10_000.0, name, null, scope.settings)
                if (hasMscsValue(motion, "keyframes")) {
                    val frames = motion.get("keyframes")
                    require(frames is JSONArray && frames.length() in 2..MSCS_MAX_KEYFRAMES) { "$name.keyframes 必须是 2～$MSCS_MAX_KEYFRAMES 项的数组" }
                    val times = (0 until frames.length()).map { position ->
                        val frame = frames.opt(position)
                        require(frame is JSONArray && frame.length() == 2 && frame.opt(0) is Number && frame.opt(1) is Number) {
                            "$name.keyframes[$position] 必须是 [时间, 数值]" }
                        frame.getDouble(0)
                    }
                    require(times.first() == 0.0 && times.last() == 1.0 && times.zipWithNext().all { (a, b) -> a < b }) {
                        "$name.keyframes 的时间必须从 0 到 1 依次变大" }
                } else require(hasMscsValue(motion, "to")) { "$name 缺少 to 或 keyframes" }
                validateMscsTiming(motion, name)
                for (key in MSCS_TRACK_START_FIELDS) clampMscsLayoutNumber(motion, key, 0.0, 10_000.0, name, null, emptyMap())
                if (hasMscsValue(motion, "automixContinue")) require(motion.get("automixContinue") is Boolean) { "$name.automixContinue 必须是布尔值" }
                if (hasMscsValue(motion, "loop")) {
                    val loop = motion.get("loop")
                    require(loop is Boolean || loop is Number && loop.toInt() in 1..1000) { "$name.loop 必须是布尔值或 1～1000" }
                }
                if (hasMscsValue(motion, "alternate")) require(motion.get("alternate") is Boolean) { "$name.alternate 必须是布尔值" }
                choice(motion, "onStop", MSCS_STOP_MODES.toList(), name)
                if (hasMscsValue(motion, "resetWhen")) scope.condition(requireMscsString(motion, "resetWhen", name), "$name.resetWhen")
            }
        }
    }
    if (hasMscsValue(element, "bind")) mscsGuard {
        val binds = element.get("bind")
        require(binds is JSONObject) { "$label.bind 必须是对象" }
        binds.keys().asSequence().toList().forEach { property ->
            mscsGuard {
                require(MscsProperty.of(property) != null) { "$label.bind 不支持的属性：$property，可用：$MSCS_PROPERTY_NAMES" }
                val bind = binds.opt(property)
                require(bind is JSONObject) { "$label.bind.$property 必须是对象" }
                fun checkSignal(source: String) {
                    require(scope.croissant && scope.version == 2 && (source in stageSources || isMscsLiveSignal(source) || source in mscsItemSources) || mscsSignalSupported(source) ||
                        source.startsWith("@state.") && source.substringAfter("@state.") in scope.states) {
                        "$label.bind.$property 不支持的数据：$source" }
                }
                if (bind.opt("from") is JSONArray) {
                    require(scope.croissant && scope.version == 2) { "组合绑定需要可颂 V2" }
                    val expr = bind.getJSONArray("from")
                    MscsExpression.parse(expr)
                    mscsBoundSignals(expr).forEach(::checkSignal)
                } else checkSignal(requireMscsString(bind, "from", "$label.bind.$property"))
                val range = bind.opt("range")
                if (scope.croissant && scope.version == 2 && bind.has("in")) {
                    validateCurve(bind, "$label.bind.$property", needsInput = true)
                } else require(range is JSONArray && range.length() == 2 && (0..1).all { range.opt(it) is Number }) {
                    "$label.bind.$property.range 必须是两个数字" }
            }
        }
    }
    mscsGuard { validateMscsLyricBinds(element, label, scope.croissant && scope.version == 2) }
}

private val MSCS_PROPERTY_NAMES = MscsProperty.entries.joinToString("、") { it.field }
internal val MSCS_TIME_SOURCES = setOf("@time.hour", "@time.minute", "@time.second")

internal fun mscsSignalSupported(source: String): Boolean = when {
    source.startsWith("@var.") -> source.substringAfter('.').matches(MscsName)
    source.startsWith("@gesture.") -> source.substringAfter('.') in MSCS_GESTURE_SIGNALS
    source == "@selection" || source in setOf("@nav.index", "@nav.depth", "@nav.count") -> true
    source in MSCS_TIME_SOURCES || source in MSCS_AUTOMIX_SOURCES || source == "@progress" ||
        source == MSCS_TRACK_SHIFT || source == "@lyric.progress" || source == "@volume" || source == "@tilt.x" || source == "@tilt.y" -> true
    source.startsWith("@audio.wave.") -> source.substringAfterLast('.').toIntOrNull()?.let { it in 0..63 } == true
    source.startsWith("@audio.band.") -> source.removePrefix("@audio.band.").toIntOrNull()?.let { it in 0 until MSCS_AUDIO_BANDS } == true
    source == "@audio.rms" -> true
    source.startsWith("@audio.") -> source.removePrefix("@audio.") in MSCS_AUDIO_SOURCES
    else -> false
}

private fun validateMscsTiming(owner: JSONObject, label: String) {
    clampMscsLayoutNumber(owner, "duration", 0.0, 600_000.0, label, null, emptyMap())
    clampMscsLayoutNumber(owner, "delay", 0.0, 60_000.0, label, null, emptyMap())
    if (owner.has("easingBezier")) {
        val points = owner.getJSONArray("easingBezier")
        require(points.length() == 4 && (0..3).all { i ->
            points.opt(i) is Number && points.getDouble(i) in (if (i % 2 == 0) 0.0..1.0 else -4.0..4.0)
        }) { "$label.easingBezier 需要 [x1,y1,x2,y2]，x 在 0～1 内" }
    }
    choice(owner, "curve", MscsCurve.entries.map { it.field }, label)
}

/** 背景：单层对象或多层数组，由下往上叠。 */
internal fun validateMscsExtendedBackground(layer: JSONObject, label: String, scope: MscsExtendedScope) {
    mscsGuard { validateGradient(layer, label, scope) }
    clampMscsLayoutNumber(layer, "angle", -360.0, 360.0, label, null, scope.settings)
    MSCS_EXTENDED_NUMBERS.forEach { (key, range) ->
        clampMscsLayoutNumber(layer, key, range.start, range.endInclusive, label, null, scope.settings)
    }
    validateMscsVisibility(layer, label, scope.settings, scope)
    validateMscsMotions(layer, label, scope)
}

/** visibleWhen：设置键或 @状态，前面加 ! 取反；可以写成数组，全部成立才显示。 */
internal fun validateMscsVisibility(owner: JSONObject, label: String, settings: Map<String, JSONObject>, scope: MscsExtendedScope) {
    if (hasMscsValue(owner, "visibleWhen")) mscsGuard { checkVisibility(owner, label, settings, scope) }
}

private fun checkVisibility(owner: JSONObject, label: String, settings: Map<String, JSONObject>, scope: MscsExtendedScope) {
    val raw = owner.get("visibleWhen")
    val conditions = if (raw is JSONArray) strings(raw, "$label.visibleWhen", 8)
        // 多个条件保存后写成一行，再次读取时要照样认得。
        else requireMscsString(owner, "visibleWhen", label).split('&').map(String::trim)
    conditions.forEach { text ->
        val key = parseMscsVisibleWhenKey(text)
        if (key.startsWith("@")) {
            require(key.substring(1) in scope.states) { "$label.visibleWhen 引用了未定义的状态：$key" }
            return@forEach
        }
        require(key.isNotEmpty() && MSCS_SAFE_ID.matches(key)) { "$label.visibleWhen 设置键无效：$text" }
        require(settings.containsKey(key)) { "$label.visibleWhen 引用了未定义的设置键：$key" }
    }
    if (raw is JSONArray) owner.put("visibleWhen", conditions.joinToString("&"))
}

internal fun validateMscsFlag(owner: JSONObject, key: String, label: String, settings: Map<String, JSONObject>) {
    if (!hasMscsValue(owner, key)) return
    mscsGuard {
        val raw = owner.get(key)
        val binding = (raw as? String)?.let(::parseMscsSettingBinding)
        require(raw is Boolean || binding != null && settings.containsKey(binding)) { "$label.$key 必须是 true、false 或已声明的设置绑定" }
    }
}

internal fun choice(owner: JSONObject, key: String, allowed: List<String>, label: String) {
    if (!hasMscsValue(owner, key)) return
    mscsGuard {
        val value = requireMscsString(owner, key, label)
        require(value in allowed) { "$label.$key 不支持：$value，可用：${allowed.joinToString("、")}" }
    }
}

private fun strings(raw: Any, label: String, limit: Int): List<String> = when (raw) {
    is String -> listOf(raw)
    is JSONArray -> {
        require(raw.length() in 1..limit && (0 until raw.length()).all { raw.opt(it) is String }) { "$label 必须是字符串或最多 $limit 个字符串的数组" }
        (0 until raw.length()).map(raw::getString)
    }
    else -> throw IllegalArgumentException("$label 必须是字符串或字符串数组")
}

package com.musicone.playerstyle

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.musicone.LyricWordBindings
import org.json.JSONArray
import org.json.JSONObject

/** 队列、分组里的子元素与状态覆盖都按生效状态解析；不带状态解析时没有这一项。 */
internal class MscsParseScope(val values: Map<String, Any>, val active: Set<String>)

internal data class MscsStatedElement(val json: JSONObject, val active: List<String>, val timings: Map<String, MscsTiming>,
    /** 控制显隐的那个状态自己的过渡时间；元素消失后仍要用它淡出。 */
    val presence: MscsTiming?,
    /** 没叠状态之前的写法。 */
    val base: JSONObject = json,
    /** 离开状态时另写的过渡，以及控制显隐的是哪个条件。 */
    val leaves: Map<String, MscsTiming> = emptyMap(), val presenceWhen: String? = null)

/** 把生效状态的覆盖依次叠到基础元素上，style 逐字段合并。[row] 是所在 stack 的方向，不在 stack 里时为空。 */
internal fun mscsApplyStates(element: JSONObject, active: Set<String>, row: Boolean? = null): MscsStatedElement {
    val states = element.optJSONObject("states") ?: return MscsStatedElement(element, emptyList(), emptyMap(), null)
    val conditions = states.keys().asSequence().toList().sortedWith(MSCS_CONDITION_ORDER)
    val holding = conditions.filter { mscsConditionHolds(it, active) }
    val timings = conditions.mapNotNull { condition ->
        parseMscsTiming(states.getJSONObject(condition), springy = true)?.let { condition to it }
    }.toMap()
    val leaves = conditions.mapNotNull { condition ->
        states.getJSONObject(condition).optJSONObject(MSCS_LEAVE)?.let { parseMscsTiming(it, springy = true) }?.let { condition to it }
    }.toMap()
    val presenceWhen = conditions.lastOrNull { hasMscsValue(states.getJSONObject(it), "visible") }
    val presence = presenceWhen?.let(timings::get)
    if (holding.isEmpty()) return MscsStatedElement(element, holding, timings, presence, leaves = leaves, presenceWhen = presenceWhen)
    val merged = deepCopyMscsJson(element)
    for (condition in holding) {
        val change = states.getJSONObject(condition)
        // 尺寸有比例和 dp 两种写法，覆盖了哪种就以哪种为准。
        for ((fraction, fixed) in listOf("width" to "widthDp", "height" to "heightDp"))
            if (hasMscsValue(change, fraction) && !hasMscsValue(change, fixed)) merged.remove(fixed)
        // stack 里沿排列方向的大小与 grow 二选一，后写的那种生效。
        if (row != null) {
            val main = if (row) listOf("width", "widthDp") else listOf("height", "heightDp")
            if (main.any { hasMscsValue(change, it) }) merged.remove("grow")
            else if (hasMscsValue(change, "grow")) main.forEach(merged::remove)
        }
        // scale 与分轴缩放同理，后写的整体缩放要能盖过之前的分轴值。
        if (hasMscsValue(change, "scale")) { merged.remove("scaleX"); merged.remove("scaleY") }
        change.keys().forEach { key ->
            val value = change.get(key)
            if (key == "style" && value is JSONObject) {
                val style = merged.optJSONObject("style") ?: JSONObject().also { merged.put("style", it) }
                value.keys().forEach { style.put(it, value.get(it)) }
            } else if (key !in TIMING_FIELDS) merged.put(key, value)
        }
    }
    return MscsStatedElement(merged, holding, timings, presence, element, leaves, presenceWhen)
}

private val TIME_FIELDS = listOf("duration", "delay", "curve", "easingBezier")
private val TIMING_FIELDS = TIME_FIELDS + MSCS_SPRING_NUMBERS.keys + MSCS_LEAVE

/** 一个时间字段都没写时返回空，由宿主用默认弹簧。 */
internal fun parseMscsTiming(owner: JSONObject, springy: Boolean = false): MscsTiming? {
    if (springy) parseMscsSpring(owner)?.let { return MscsTiming(320, 0, MscsCurve.SPRING, it) }
    if (TIME_FIELDS.none { hasMscsValue(owner, it) }) return null
    return MscsTiming(resolveMscsFloat(owner.optionalValue("duration"), emptyMap())?.toInt() ?: 320,
        resolveMscsFloat(owner.optionalValue("delay"), emptyMap())?.toInt() ?: 0,
        MscsCurve.of(owner.optionalTrimmedString("curve")) ?: MscsCurve.SPRING,
        bezier = owner.optJSONArray("easingBezier")?.let { points -> List(4) { points.getDouble(it).toFloat() } })
}

/** 图片写法里的设置绑定换成用户选的图；还没选时由设置的默认值决定，默认也没有就不画。 */
internal fun resolveMscsImage(raw: String?, values: Map<String, Any>): String? {
    if (raw == null) return null
    val binding = parseMscsSettingBinding(raw) ?: return raw
    return (values[binding] as? String)?.takeIf { it.isNotBlank() }
}

internal fun parseMscsExtras(stated: MscsStatedElement, type: String, scope: MscsParseScope): MscsElementExtras {
    val element = stated.json
    val values = scope.values
    val style = element.optJSONObject("style") ?: JSONObject()
    fun number(owner: JSONObject, key: String) = resolveMscsFloat(owner.optionalValue(key), values)
    fun styled(key: String): Float? = MSCS_EXTENDED_STYLE_NUMBERS.getValue(key).let { range ->
        number(style, key)?.coerceIn(range.start.toFloat(), range.endInclusive.toFloat()) }
    fun color(key: String) = parseMscsColor(style.optionalValue(key), values)
    fun flag(key: String) = number(style, key)?.let { it != 0f }
    fun image(owner: JSONObject, key: String) = resolveMscsImage(owner.optionalTrimmedString(key), values)
    val scale = number(element, "scale") ?: 1f
    val fade = listOf("fadeLeft", "fadeTop", "fadeRight", "fadeBottom").map { styled(it) ?: 0f }
    val icons = MscsIcons(image(style, "icon"), image(style, "activeIcon"), image(style, "shuffleIcon"), image(style, "repeatOneIcon"))
    return MscsElementExtras(
        rotate = number(element, "rotate") ?: 0f,
        scaleX = scale * (number(element, "scaleX") ?: 1f),
        scaleY = scale * (number(element, "scaleY") ?: 1f),
        pivot = element.optJSONArray("pivot")?.let { Offset(it.optDouble(0, .5).toFloat(), it.optDouble(1, .5).toFloat()) } ?: Offset(.5f, .5f),
        shadow = styled("shadow")?.takeIf { it > 0f }?.let {
            MscsShadow(it, color("shadowColor") ?: Color.Black.copy(alpha = .35f), styled("shadowX") ?: 0f, styled("shadowY") ?: it / 3f) },
        borderDp = styled("border") ?: 0f,
        borderColor = color("borderColor"),
        fade = if (fade.all { it == 0f }) null else MscsFade(fade[0], fade[1], fade[2], fade[3]),
        mask = image(style, "mask"),
        font = style.optionalTrimmedString("font"),
        tint = color("tint"),
        asset = image(element, "asset"),
        fit = when (element.optionalTrimmedString("fit")) { "contain" -> MscsFit.CONTAIN; "fill" -> MscsFit.FILL; else -> MscsFit.COVER },
        shape = when (element.optionalTrimmedString("shape")) {
            "circle" -> MscsShapeKind.CIRCLE; "line" -> MscsShapeKind.LINE; "ring" -> MscsShapeKind.RING; else -> MscsShapeKind.RECT },
        gradient = parseMscsGradient(style, values, styled("gradientAngle") ?: 180f),
        text = element.optionalValue("text") as? String,
        maxLines = styled("maxLines")?.toInt() ?: 1,
        marquee = flag("marquee") ?: true,
        icons = icons.takeIf { it != MscsIcons(null, null, null, null) },
        ring = if (style.optionalTrimmedString("progress") == "ring" || element.optionalTrimmedString("shape") == "ring")
            MscsRingSpec(styled("startAngle") ?: 0f, styled("sweepAngle") ?: 360f, flag("touch") != false) else null,
        verticalProgress = if (type in setOf("progress", "volume") && style.optionalTrimmedString("progress") == "vertical")
            MscsVerticalProgressSpec(flag("touch") != false, flag("inverted") == true) else null,
        touch = flag("touch") != false,
        clip = flag("clip") != false,
        lyricStage = element.optJSONObject("lyricStage")?.let { readStage(it, values) },
        textGlow = readGlows(element.optJSONArray("textGlow"), values),
        wordBinds = if (type == "lyrics") parseMscsWordBinds(element) else LyricWordBindings.None,
        lineMotion = if (type == "lyrics") parseMscsLineBinds(element) else null,
        thumb = image(style, "thumb"),
        thumbDp = styled("thumbSize") ?: 16f,
        thumbOpacity = styled("thumbOpacity") ?: 1f,
        trackOpacity = styled("trackOpacity") ?: 1f,
        playedOpacity = styled("playedOpacity") ?: 1f,
        cover = if (type == "artwork") parseMscsCover(style, values) else null,
        queue = if (type == "queueList") parseMscsQueue(element, values) else null,
        viewport = if (type == "viewport") parseViewport(element, values) else null,
        interaction = element.optJSONObject("gestures")?.let { parseInteraction(it, values) },
        drawing = parseMscsDrawing(element, values),
        gestures = parseMscsGestures(element),
        drag = parseMscsDrag(element),
        entrance = style.optString("entrance", "auto"),
        motions = parseMscsMotions(element, values),
        binds = parseMscsBinds(element),
        activeStates = stated.active,
        timings = stated.timings,
        presence = stated.presence,
        leaves = stated.leaves,
        presenceWhen = stated.presenceWhen,
        // stack 的子元素已经摊平到同一层，不在这里再放一份。
        children = if (type == MSCS_STACK) emptyList() else (element.optJSONArray("elements") ?: element.optJSONObject("item")?.optJSONArray("elements"))
            ?.let { parseMscsElements(it, values, scope) }
            ?.let { mscsVisibleSpecs(it, values, scope.active) } ?: emptyList(),
        extents = if (type == "lyrics") mscsExtents(stated.base, values) else emptyList(),
        stateful = hasMscsValue(element, "states"),
        fixedOrientation = element.opt("fixedOrientation") == true,
        moving = hasMscsValue(element, "animate") || hasMscsValue(element, "bind") || mscsDeclaresTransform(element) ||
            element.opt("fixedOrientation") == true ||
            element.optJSONObject("states")?.let { states -> states.keys().asSequence().any { states.optJSONObject(it)?.let(::mscsDeclaresTransform) == true } } == true,
    )
}

private fun mscsExtents(element: JSONObject, values: Map<String, Any>): List<MscsExtent> {
    val states = element.optJSONObject("states")
    fun read(owner: JSONObject, base: MscsExtent?): MscsExtent {
        val fixed = resolveMscsFloat(owner.optionalValue("heightDp"), values)
        val fraction = resolveMscsFloat(owner.optionalValue("height"), values)
        val focus = owner.optJSONObject("style")?.let { resolveMscsFloat(it.optionalValue("position"), values) }
        val own = fixed != null || fraction != null
        return MscsExtent(if (own) fixed else base?.heightDp, if (own) fraction else base?.heightFraction,
            (focus ?: base?.focus ?: MSCS_LYRIC_FOCUS).coerceIn(0f, 1f))
    }
    val base = read(element, null)
    return listOf(base) + (states?.keys()?.asSequence()?.mapNotNull(states::optJSONObject)?.map { read(it, base) }?.toList() ?: emptyList())
}

private fun mscsDeclaresTransform(owner: JSONObject) = MSCS_EXTENDED_NUMBERS.keys.any { hasMscsValue(owner, it) }

/** 角度与 CSS 一致：0 朝上，90 朝右，180 朝下。 */
internal fun parseMscsGradient(owner: JSONObject, values: Map<String, Any>, angle: Float): MscsGradient? {
    val raw = owner.optJSONArray("colors") ?: return null
    val colors = (0 until raw.length()).map { parseMscsColor(raw.opt(it), values) ?: Color.Transparent }
    val stops = owner.optJSONArray("stops")?.let { list -> (0 until list.length()).map { list.optDouble(it).toFloat() } }
    return MscsGradient(when (owner.optionalTrimmedString("gradient")) {
        "radial" -> MscsGradientKind.RADIAL; "sweep" -> MscsGradientKind.SWEEP; else -> MscsGradientKind.LINEAR
    }, colors, stops?.takeIf { it.size == colors.size }, angle)
}

private fun parseMscsCover(style: JSONObject, values: Map<String, Any>): MscsCoverSpec? {
    fun number(key: String) = resolveMscsFloat(style.optionalValue(key), values)
    val transition = when (style.optionalTrimmedString("transition")) {
        "slide" -> MscsTrackTransition.SLIDE; "flip" -> MscsTrackTransition.FLIP; "scale" -> MscsTrackTransition.SCALE
        "none" -> MscsTrackTransition.NONE; else -> MscsTrackTransition.FADE
    }
    val swipe = number("swipe")?.let { it != 0f } ?: false
    val automix = number("automix")?.let { it != 0f } ?: false
    val spec = MscsCoverSpec(transition, number("transitionMs")?.toInt()?.coerceIn(0, 3000), swipe,
        (number("neighborScale") ?: 1f).coerceIn(.1f, 1.5f), (number("neighborOpacity") ?: 0f).coerceIn(0f, 1f),
        (number("neighborGap") ?: 16f).coerceIn(-500f, 500f),
        (number("neighborsBefore") ?: 1f).toInt().coerceIn(0, MSCS_MAX_COVER_NEIGHBORS),
        (number("neighborsAfter") ?: 1f).toInt().coerceIn(0, MSCS_MAX_COVER_NEIGHBORS),
        automix = automix, atRest = number("neighborsAtRest")?.let { it != 0f } ?: true)
    // 普通淡变沿用经典封面组件，包括自然过渡时跟随过渡时钟。
    return spec.takeIf { swipe || automix || transition != MscsTrackTransition.FADE || hasMscsValue(style, "transitionMs") }
}

private fun parseMscsQueue(element: JSONObject, values: Map<String, Any>): MscsQueueSpec {
    val item = element.optJSONObject("item") ?: JSONObject()
    fun number(owner: JSONObject, key: String) = resolveMscsFloat(owner.optionalValue(key), values)
    return MscsQueueSpec((number(element, "count") ?: MSCS_MAX_QUEUE_ITEMS.toFloat()).toInt().coerceIn(1, MSCS_MAX_QUEUE_ITEMS),
        element.optionalTrimmedString("start") == "current", element.optionalTrimmedString("direction") == "horizontal",
        number(item, "widthDp")?.coerceIn(16f, MSCS_MAX_SIZE_DP.toFloat()),
        (number(item, "heightDp") ?: 64f).coerceIn(16f, MSCS_MAX_SIZE_DP.toFloat()), (number(item, "gap") ?: 0f).coerceIn(0f, 200f),
        element.optBoolean("selectable") || element.optString("direction") in setOf("ring", "stack"), parseMscsColor(element.optionalValue("highlight"), values),
        element.optString("direction", "vertical"), element.optString("start") == "all", element.optString("start") == "previous", columns = element.optInt("columns", 2).coerceIn(1, 12))
}

private fun parseMscsGestures(element: JSONObject): Map<MscsGesture, List<MscsAction>> = buildMap {
    for (gesture in MscsGesture.entries) {
        val actions = when (val raw = element.optionalValue(gesture.field)) {
            is String -> listOf(raw)
            is JSONArray -> (0 until raw.length()).map { raw.optString(it) }
            else -> continue
        }.mapNotNull(::parseMscsAction)
        if (actions.isNotEmpty()) put(gesture, actions)
    }
}

internal fun parseMscsMotions(element: JSONObject, values: Map<String, Any>): List<MscsMotionSpec> {
    val raw = element.optJSONArray("animate") ?: return emptyList()
    return (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }.mapNotNull { motion ->
        val property = MscsProperty.of(motion.optionalTrimmedString("property")) ?: return@mapNotNull null
        val trigger = motion.optionalTrimmedString("when") ?: return@mapNotNull null
        val frames = motion.optJSONArray("keyframes")?.let { list ->
            (0 until list.length()).mapNotNull { list.optJSONArray(it) }.map { MscsKeyframe(it.optDouble(0).toFloat(), it.optDouble(1).toFloat()) }
        } ?: listOf(MscsKeyframe(0f, resolveMscsFloat(motion.optionalValue("from"), values) ?: property.rest),
            MscsKeyframe(1f, resolveMscsFloat(motion.optionalValue("to"), values) ?: property.rest))
        val repeat = when (val loop = motion.optionalValue("loop")) { true -> 0; is Number -> loop.toInt().coerceAtLeast(1); else -> 1 }
        val event = trigger in MSCS_MOTION_EVENTS
        MscsMotionSpec(trigger, property, frames,
            // 循环默认匀速，单次默认与宿主其他动效同一条曲线。
            (parseMscsTiming(motion) ?: MscsTiming(320, 0, MscsCurve.SMOOTH)).let {
                if (repeat != 1 && !hasMscsValue(motion, "curve")) it.copy(curve = MscsCurve.LINEAR) else it },
            if (event && repeat == 0) 1 else repeat, motion.optionalValue("alternate") == true,
            when (motion.optionalTrimmedString("onStop")) { "hold" -> false; "reset" -> true; else -> repeat == 1 },
            motion.optionalTrimmedString("resetWhen"),
            mscsTrackStart(trigger, property, !event && repeat == 0, motion.optionalValue("alternate") == true,
                resolveMscsFloat(motion.optionalValue("trackDelay"), emptyMap())?.toInt(),
                resolveMscsFloat(motion.optionalValue("trackRamp"), emptyMap())?.toInt()),
            automixContinue = motion.optionalValue("automixContinue") == true)
    }
}

internal fun parseMscsBinds(element: JSONObject): List<MscsBindSpec> {
    val raw = element.optJSONObject("bind") ?: return emptyList()
    return raw.keys().asSequence().toList().mapNotNull { name ->
        val bind = raw.optJSONObject(name) ?: return@mapNotNull null
        val range = bind.optJSONArray("range") ?: return@mapNotNull null
        MscsBindSpec(MscsProperty.of(name) ?: return@mapNotNull null, bind.optString("from"),
            range.optDouble(0).toFloat(), range.optDouble(1).toFloat(),
            bind.optJSONArray("from")?.let { MscsExpression.parse(it) }, if (bind.has("in") && bind.optJSONArray("in")?.length() == range.length()) parseCurve(bind) else null)
    }
}

/** 布局里任何一处 bind 用到的实时数据，决定要不要开律动分析和传感器。 */
internal fun mscsBoundSignals(node: Any?): Set<String> {
    val found = HashSet<String>()
    fun visit(value: Any?) {
        when (value) {
            is String -> if (value.startsWith("@")) found.add(value)
            is JSONObject -> value.keys().forEach { key ->
                val child = value.opt(key)
                if (key == "draw" && child is JSONArray && (0 until child.length()).any {
                        child.optJSONObject(it)?.optString("kind") in setOf("wave", "spectrum") }) found.add("@audio.level")
                if (child is String && child.startsWith("@")) found.add(child)
                visit(child)
            }
            is JSONArray -> for (index in 0 until value.length()) visit(value.opt(index))
        }
    }
    visit(node)
    return found
}

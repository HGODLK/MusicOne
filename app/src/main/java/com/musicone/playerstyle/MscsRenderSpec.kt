package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.ui.graphics.Color
import com.musicone.sourceintegration.HostElementStyle
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** 元素锚点：表示元素自身的哪个归一化点对准布局坐标。 */
internal enum class MscsAnchor(val fractionX: Float, val fractionY: Float) {
    TOP_LEFT(0f, 0f),
    TOP_CENTER(.5f, 0f),
    TOP_RIGHT(1f, 0f),
    CENTER_LEFT(0f, .5f),
    CENTER(.5f, .5f),
    CENTER_RIGHT(1f, .5f),
    BOTTOM_LEFT(0f, 1f),
    BOTTOM_CENTER(.5f, 1f),
    BOTTOM_RIGHT(1f, 1f),
}

/** 背景类型与 schema 中的取值一一对应；COVER 为当前封面。 */
internal enum class MscsBackgroundType { SOLID, GRADIENT, IMAGE, VIDEO, FLOW, COVER }

internal data class MscsBackgroundSpec(
    val type: MscsBackgroundType,
    val color: Color?,
    val endColor: Color?,
    val asset: String?,
    val opacity: Float = 1f,
    val blurDp: Float = 0f,
    /** 多色渐变、位移缩放与动画；不带状态解析时为空。 */
    val extras: MscsElementExtras? = null,
    /** 在清单数组里的位置；某一层按状态显隐时其余层不会错位。 */
    val slot: Int = 0,
    val preview: MscsTravel? = null,
    val showWhenOn: Boolean = true,
)

internal data class MscsElementSpec(
    val id: String,
    val type: String,
    val anchor: MscsAnchor,
    val relativeTo: String?,
    val x: Float,
    val y: Float,
    val dxDp: Float,
    val dyDp: Float,
    val widthFraction: Float?,
    val heightFraction: Float?,
    val widthDp: Float?,
    val heightDp: Float?,
    val visibleWhen: String?,
    val opacity: Float = 1f,
    val blurDp: Float = 0f,
    val style: HostElementStyle = HostElementStyle.None,
    /** 状态、动画、手势与其余外观；不带状态解析时为空。 */
    val extras: MscsElementExtras? = null,
    val visible: Boolean = true,
    /** 尺寸上下限；没写时为空。 */
    val limits: MscsLimits? = null,
    /** 自己是 stack 时的排法，以及自己被哪个 stack 排。 */
    val stack: MscsStackSpec? = null,
    val flow: MscsFlowItem? = null,
    /** 固定的宽高比（宽除以高）；没写时为空。 */
    val aspect: Float? = null,
    val sharedId: String? = null,
)

internal data class MscsLayoutSpec(
    val background: MscsBackgroundSpec?,
    val elements: List<MscsElementSpec>,
    /** 文字与图标颜色；未声明时由渲染层取默认浅色。 */
    val contentColor: Color? = null,
    /** 由下往上的全部背景层，首层即 background。 */
    val backgrounds: List<MscsBackgroundSpec> = listOfNotNull(background),
    val baseColor: Color? = null,
    /** 为 true 时 @cover.* 与布局颜色跟随自然过渡听感曲线平滑过渡。 */
    val automixColor: Boolean = false,
)

internal data class MscsSize(val width: Float, val height: Float)

internal data class MscsRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** 解析后的可渲染元素；shared 非空时由宿主开合编排接管几何目标。 */
internal data class MscsRenderElement(
    val spec: MscsElementSpec,
    val shared: PlayerSharedElement?,
)

/**
 * 归一化外部传入的形态名；未知输入时回退到宿主的 PlayerPageForm，
 * 避免旋转交接瞬间拿到空串导致整页元素消失。
 */
internal fun mscsNormalizedForm(form: String, fallback: PlayerPageForm? = null): String {
    val trimmed = form.trim()
    if (trimmed in MSCS_LAYOUT_FORMS) return trimmed
    return when (fallback) {
        PlayerPageForm.PHONE_PORTRAIT -> "phonePortrait"
        PlayerPageForm.PHONE_LANDSCAPE -> "phoneLandscape"
        PlayerPageForm.TABLET -> "tabletPortrait"
        null -> trimmed
    }
}

/** 反向横屏缺少独立布局时复用正向横屏，保证旋转前后视觉连续。 */
internal fun mscsLayoutForms(form: String, fallback: PlayerPageForm? = null): List<String> {
    val normalized = mscsNormalizedForm(form, fallback)
    return if (normalized == "phoneLandscapeReverse") {
        listOf("phoneLandscapeReverse", "phoneLandscape")
    } else {
        listOf(normalized)
    }
}

/**
 * 解析一个布局对象，并把 `$key` 形式的数值/颜色绑定替换为 rememberMscsValues 的当前值。
 * active 是此刻成立的状态；为空时只解析位置和基础外观。
 */
internal fun parseMscsLayout(layout: JSONObject, values: Map<String, Any>, active: Set<String>? = null): MscsLayoutSpec {
    val scope = active?.let { MscsParseScope(values, it) }
    val raw = layout.optionalValue("background")
    val layers = when {
        raw is JSONObject -> listOf(raw)
        raw is JSONArray && scope != null -> (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }
        else -> emptyList()
    }.mapIndexedNotNull { slot, layer ->
        if (scope != null && !mscsVisible(layer.optionalTrimmedString("visibleWhen"), values, scope.active)) null
        else parseMscsBackground(layer, values, scope).copy(slot = slot)
    }
    val elements = layout.optJSONArray("elements")?.let { parseMscsElements(it, values, scope) } ?: emptyList()
    val automixColor = resolveMscsFloat(layout.optionalValue("automixColor"), values)?.let { it != 0f } ?: false
    return MscsLayoutSpec(layers.firstOrNull(), elements, parseMscsColor(layout.optionalValue("contentColor"), values), layers,
        if (scope == null) null else parseMscsColor(layout.optionalValue("baseColor"), values), automixColor)
}

/** stack 的子元素摊平到同一层，联动飞入、转屏和状态过渡照旧按元素处理。 */
internal fun parseMscsElements(raw: JSONArray, values: Map<String, Any>, scope: MscsParseScope?,
    owner: MscsStackOwner? = null): List<MscsElementSpec> =
    (0 until raw.length()).flatMap { index ->
        val source = raw.optJSONObject(index) ?: return@flatMap emptyList()
        val element = parseMscsElement(source, index, values, scope, owner) ?: return@flatMap emptyList()
        val children = source.optJSONArray("elements").takeIf { element.stack != null } ?: return@flatMap listOf(element)
        listOf(element) + parseMscsElements(children, values, scope, MscsStackOwner(element.id, requireNotNull(element.stack)))
    }

private fun parseMscsBackground(background: JSONObject, values: Map<String, Any>, scope: MscsParseScope?): MscsBackgroundSpec {
    val type = when (background.optionalTrimmedString("type")?.lowercase(Locale.ROOT)) {
        "gradient" -> MscsBackgroundType.GRADIENT
        "video" -> MscsBackgroundType.VIDEO
        "image" -> MscsBackgroundType.IMAGE
        "flow" -> MscsBackgroundType.FLOW
        "cover" -> MscsBackgroundType.COVER
        else -> MscsBackgroundType.SOLID
    }
    val color = parseMscsColor(background.optionalValue("color"), values)
    val endColor = parseMscsColor(background.optionalValue("endColor"), values)
    val asset = background.optionalTrimmedString("asset").let { if (scope == null) it else resolveMscsImage(it, values) }
    val opacity = (resolveMscsFloat(background.optionalValue("opacity"), values) ?: 1f).coerceIn(0f, 1f)
    return MscsBackgroundSpec(
        type = type,
        color = color,
        endColor = endColor,
        asset = asset,
        opacity = opacity,
        blurDp = parseMscsBlur(background, values),
        extras = scope?.let {
            val scale = resolveMscsFloat(background.optionalValue("scale"), values) ?: 1f
            MscsElementExtras(rotate = resolveMscsFloat(background.optionalValue("rotate"), values) ?: 0f,
                scaleX = scale * (resolveMscsFloat(background.optionalValue("scaleX"), values) ?: 1f),
                scaleY = scale * (resolveMscsFloat(background.optionalValue("scaleY"), values) ?: 1f),
                gradient = parseMscsGradient(background, values, resolveMscsFloat(background.optionalValue("angle"), values) ?: 180f),
                motions = parseMscsMotions(background, values), binds = parseMscsBinds(background))
        },
    )
}

private fun parseMscsElement(
    source: JSONObject,
    index: Int,
    values: Map<String, Any>,
    scope: MscsParseScope?,
    owner: MscsStackOwner?,
): MscsElementSpec? {
    val type = source.optionalTrimmedString("type") ?: return null
    if (type !in MSCS_ELEMENT_TYPES && (scope == null || type !in MSCS_EXTENDED_TYPES)) return null
    val stated = scope?.let { mscsApplyStates(source, it.active, owner?.spec?.horizontal) }
    val element = stated?.json ?: source
    val id = element.optionalTrimmedString("id")?.takeIf { it.isNotEmpty() } ?: "element-$index"
    val relativeTo = element.optionalTrimmedString("relativeTo")?.takeIf { it.isNotEmpty() }
    val width = resolveMscsFloat(element.optionalValue("width"), values)?.coerceIn(0f, 1f)
    val height = resolveMscsFloat(element.optionalValue("height"), values)?.coerceIn(0f, 1f)
    val widthDp = resolveMscsFloat(element.optionalValue("widthDp"), values)
        ?.coerceIn(0f, MSCS_MAX_SIZE_DP.toFloat())
    val heightDp = resolveMscsFloat(element.optionalValue("heightDp"), values)
        ?.coerceIn(0f, MSCS_MAX_SIZE_DP.toFloat())
    return MscsElementSpec(
        id = id,
        type = type,
        anchor = parseMscsAnchor(element.optionalTrimmedString("anchor")),
        relativeTo = relativeTo,
        // schema 会补齐 x/y=0；这里保持同样默认值，避免校验层与渲染层语义漂移。
        x = resolveMscsFloat(element.optionalValue("x"), values)
            ?.coerceIn(MSCS_MIN_POSITION.toFloat(), MSCS_MAX_POSITION.toFloat()) ?: 0f,
        y = resolveMscsFloat(element.optionalValue("y"), values)
            ?.coerceIn(MSCS_MIN_POSITION.toFloat(), MSCS_MAX_POSITION.toFloat()) ?: 0f,
        dxDp = (resolveMscsFloat(element.optionalValue("dx"), values) ?: 0f)
            .coerceIn(-MSCS_MAX_OFFSET_DP.toFloat(), MSCS_MAX_OFFSET_DP.toFloat()),
        dyDp = (resolveMscsFloat(element.optionalValue("dy"), values) ?: 0f)
            .coerceIn(-MSCS_MAX_OFFSET_DP.toFloat(), MSCS_MAX_OFFSET_DP.toFloat()),
        widthFraction = width,
        heightFraction = height,
        widthDp = widthDp,
        heightDp = heightDp,
        visibleWhen = element.optionalTrimmedString("visibleWhen")?.takeIf { it.isNotEmpty() },
        opacity = (resolveMscsFloat(element.optionalValue("opacity"), values) ?: 1f).coerceIn(0f, 1f),
        blurDp = parseMscsBlur(element, values),
        style = element.optJSONObject("style")?.let { parseMscsStyle(it, values, extended = scope != null) } ?: HostElementStyle.None,
        extras = if (scope == null || stated == null) null else parseMscsExtras(stated, type, scope),
        visible = scope == null || element.optionalValue("visible") != false,
        limits = if (scope == null) null else parseMscsLimits(element, values),
        stack = if (scope == null || type != MSCS_STACK) null else parseMscsStack(element, values),
        flow = if (owner == null) null else parseMscsFlowItem(element, values, owner, index),
        sharedId = if (scope != null) element.optionalTrimmedString("sharedId") else null,
        aspect = if (scope == null) null else parseMscsAspect(element, values),
    )
}

internal fun parseMscsAnchor(raw: String?): MscsAnchor = when (raw?.trim()) {
    "topLeft" -> MscsAnchor.TOP_LEFT
    "topCenter" -> MscsAnchor.TOP_CENTER
    "topRight" -> MscsAnchor.TOP_RIGHT
    "centerLeft" -> MscsAnchor.CENTER_LEFT
    "centerRight" -> MscsAnchor.CENTER_RIGHT
    "bottomLeft" -> MscsAnchor.BOTTOM_LEFT
    "bottomCenter" -> MscsAnchor.BOTTOM_CENTER
    "bottomRight" -> MscsAnchor.BOTTOM_RIGHT
    "center" -> MscsAnchor.CENTER
    else -> MscsAnchor.CENTER
}

private fun parseMscsBlur(obj: JSONObject, values: Map<String, Any>): Float {
    var result: Float? = null
    for (key in listOf("blur", "blurRadius", "blurDp")) {
        val value = resolveMscsFloat(obj.optionalValue(key), values)
        if (value != null) {
            result = value
            break
        }
    }
    return (result ?: 0f).coerceIn(0f, MSCS_MAX_BLUR_DP.toFloat())
}

internal fun JSONObject.optionalValue(key: String): Any? =
    if (hasMscsValue(this, key)) opt(key) else null

internal fun JSONObject.optionalTrimmedString(key: String): String? =
    (optionalValue(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }

/**
 * 读取数值字段：数字原样返回；字符串 `$key` 从设置值表读取并转换为浮点数。
 * choice 选项若为数字字符串也在此兼容，未知或非法值返回 null 交给上层默认值。
 */
internal fun resolveMscsFloat(raw: Any?, values: Map<String, Any>): Float? {
    return when (val value = resolveMscsBinding(raw, values)) {
        is Number -> value.toFloat().takeIf { it.isFinite() }
        is Boolean -> if (value) 1f else 0f
        is String -> value.trim().toFloatOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

/** 解析 `$key` 绑定；同时兼容 values 直接以 `$key` 作键的旧写法。 */
private fun resolveMscsBinding(raw: Any?, values: Map<String, Any>): Any? {
    if (raw !is String) return raw
    val trimmed = raw.trim()
    if (!trimmed.startsWith("$")) return trimmed
    val key = if (trimmed.startsWith("\${") && trimmed.endsWith("}")) {
        trimmed.substring(2, trimmed.length - 1).trim()
    } else {
        trimmed.substring(1).trim()
    }
    if (key.isEmpty()) return null
    return values[key] ?: values[trimmed] ?: values["$" + key]
}

/**
 * 解析颜色字段：支持 schema 允许的 #RGB/#ARGB/#RRGGBB/#AARRGGBB、transparent，
 * 以及 slider/choice 通过 `$key` 返回的数字 ARGB 或颜色字符串。
 */
internal fun parseMscsColor(raw: Any?, values: Map<String, Any>): Color? {
    return when (val value = resolveMscsBinding(raw, values)) {
        is Int -> parseMscsColorBits(value.toLong() and 0xFFFF_FFFFL)
        is Long -> parseMscsColorBits(value)
        is Number -> {
            val number = value.toDouble()
            if (!number.isFinite() || number < 0.0 || number > 0xFFFF_FFFFL.toDouble()) null
            else parseMscsColorBits(number.toLong())
        }
        is String -> when {
            value.trim().startsWith(MSCS_COVER_PREFIX, ignoreCase = true) -> resolveMscsCoverColor(value, values)
            value.trim().startsWith(MSCS_COLOR_PREFIX) -> resolveMscsNamedColor(value, values)
            else -> parseMscsColorText(value)
        }
        else -> null
    }
}

private fun parseMscsColorBits(bits: Long): Color {
    val argb = bits and 0xFFFF_FFFFL
    // 六位以内按不透明 RGB 处理，超过六位则视为已带 alpha 的 ARGB。
    val normalized = if (argb <= 0x00FF_FFFFL) argb or 0xFF00_0000L else argb
    return Color(normalized)
}

private fun parseMscsColorText(raw: String): Color? {
    val text = raw.trim().lowercase(Locale.ROOT)
    if (text == "transparent") return Color.Transparent
    val hex = when {
        text.startsWith("#") -> text.substring(1)
        text.startsWith("0x") -> text.substring(2)
        else -> text
    }
    if (hex.isEmpty() || hex.length !in setOf(3, 4, 6, 8)) return null
    if (hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    val expanded = when (hex.length) {
        3 -> "ff" + hex.map { "$it$it" }.joinToString("")
        4 -> hex.map { "$it$it" }.joinToString("")
        6 -> "ff$hex"
        else -> hex
    }
    val parsed = expanded.toLongOrNull(16) ?: return null
    return Color(parsed)
}

/**
 * 评估 visibleWhen。switch 用布尔值；slider 0 视为关闭；choice 的非空且非 false/0/off 文案视为开启。
 * 缺失设置键时保持可见，避免设置值尚未准备完成就隐藏关键控件。
 */
internal fun mscsVisible(visibleWhen: String?, values: Map<String, Any>, active: Set<String>? = null): Boolean {
    val raw = visibleWhen?.trim().orEmpty()
    if (raw.isEmpty()) return true
    if (active != null) {
        if ('&' in raw) return raw.split('&').all { mscsVisible(it, values, active) }
        val state = raw.removePrefix("!").trim()
        if (state.startsWith("@")) return (state.substring(1) in active) != raw.startsWith("!")
    }
    var negate = false
    var key = raw
    if (key.startsWith("!")) {
        negate = true
        key = key.substring(1).trim()
    }
    if (key.startsWith("$")) key = key.substring(1).trim()
    if (key.isEmpty() || key !in values) return true
    val visible = when (val value = values[key]) {
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> {
            val text = value.trim().lowercase(Locale.ROOT)
            text.isNotEmpty() && text !in setOf("false", "0", "off", "no", "关闭")
        }
        null -> false
        else -> true
    }
    return if (negate) !visible else visible
}

/** 元素类型到宿主开合共享元素的映射。 */
internal fun mscsSharedElementOf(type: String): PlayerSharedElement? = when (type) {
    "artwork" -> PlayerSharedElement.ARTWORK
    "title" -> PlayerSharedElement.TITLE
    "artist" -> PlayerSharedElement.ARTIST
    "playPause" -> PlayerSharedElement.PLAY_PAUSE
    else -> null
}

/**
 * 生成实际渲染列表：
 * 共享目标与可见性同源，同一类型只包裹首个目标。
 */
internal fun mscsRenderElements(
    elements: List<MscsElementSpec>,
    values: Map<String, Any>,
    active: Set<String>? = null,
    rootArtworkOnly: Boolean = true,
): List<MscsRenderElement> {
    val result = ArrayList<MscsRenderElement>(elements.size)
    val wrapped = HashSet<PlayerSharedElement>()
    for (spec in mscsVisibleSpecs(elements, values, active)) {
        val shared = mscsSharedElementOf(spec.type)?.takeIf {
            (!rootArtworkOnly || it != PlayerSharedElement.ARTWORK || spec.acceptsArtworkFlight()) && wrapped.add(it)
        }
        result += MscsRenderElement(spec, shared)
    }
    return result
}

/** 渲染节点稳定键：跨形态旋转时同一 id 保持组合状态，重复 id 追加序号避免 key 冲突。 */
internal fun mscsElementKeys(elements: List<MscsRenderElement>): List<String> {
    val occurrences = HashMap<String, Int>()
    return elements.map { element ->
        val base = element.spec.id.ifBlank { "element" }
        val count = occurrences[base] ?: 0
        occurrences[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}

/** 按 relativeTo 与所在 stack 排序，父元素先测量先定位；循环依赖时退化为声明顺序，避免死循环。 */
internal fun mscsDependencyOrder(elements: List<MscsElementSpec>): List<Int> {
    val indexById = HashMap<String, Int>()
    for (index in elements.indices) if (elements[index].id !in indexById) indexById[elements[index].id] = index
    val state = IntArray(elements.size)
    val order = ArrayList<Int>(elements.size)
    fun visit(index: Int) {
        if (state[index] != 0) return
        state[index] = 1
        val parent = (elements[index].flow?.stack ?: elements[index].relativeTo)?.let { indexById[it] }
        if (parent != null && parent != index && state[parent] == 0) visit(parent)
        state[index] = 2
        order += index
    }
    for (index in elements.indices) visit(index)
    return order
}

/** 计算元素某一轴的像素尺寸；dp 显式尺寸优先于比例尺寸，均未提供时返回 null 表示随内容测量。 */
internal fun mscsTargetDimensionPx(
    explicitDp: Float?,
    fraction: Float?,
    referenceSizePx: Float,
    maxPx: Int,
    density: Float,
): Int? {
    val raw = when {
        explicitDp != null -> explicitDp * density
        fraction != null -> referenceSizePx * fraction
        else -> return null
    }
    if (!raw.isFinite() || raw <= 0f) return 0
    return raw.roundToInt().coerceIn(0, maxPx.coerceAtLeast(0))
}

/** 以参照矩形为坐标系，把元素锚点放到 (x, y) 比例位置并叠加 dp 偏移。 */
internal fun mscsElementRect(
    spec: MscsElementSpec,
    size: MscsSize,
    reference: MscsRect,
    density: Float,
): MscsRect {
    val pointX = reference.left + reference.width * spec.x + spec.dxDp * density
    val pointY = reference.top + reference.height * spec.y + spec.dyDp * density
    val left = pointX - size.width * spec.anchor.fractionX
    val top = pointY - size.height * spec.anchor.fractionY
    return MscsRect(left, top, left + size.width, top + size.height)
}

/** 纯函数版矩形解析，供单测验证锚点、relativeTo 与循环兜底；Compose 测量阶段复用同一公式。 */
internal fun resolveMscsRects(
    specs: List<MscsElementSpec>,
    sizes: List<MscsSize>,
    contentWidth: Float,
    contentHeight: Float,
    density: Float,
): List<MscsRect> {
    val base = MscsRect(0f, 0f, contentWidth, contentHeight)
    val indexById = HashMap<String, Int>()
    for (index in specs.indices) if (specs[index].id !in indexById) indexById[specs[index].id] = index
    val resolved = arrayOfNulls<MscsRect>(specs.size)
    val stacks = mscsStackLayout(specs, density) { index, _, _ -> sizes.getOrElse(index) { MscsSize(0f, 0f) } }
    fun resolve(index: Int, visiting: MutableSet<Int>): MscsRect {
        resolved[index]?.let { return it }
        if (!visiting.add(index)) return base
        specs[index].flow?.let { flow ->
            indexById[flow.stack]?.let { resolve(it, visiting) }
            return (stacks?.slot(index) ?: base).also { resolved[index] = it }
        }
        val parent = specs[index].relativeTo?.let { indexById[it] }
        val reference = if (parent != null && parent != index) resolve(parent, visiting) else base
        visiting.remove(index)
        val rect = if (specs[index].stack != null) requireNotNull(stacks).solve(index, reference, contentWidth, contentHeight)
            else mscsElementRect(specs[index], sizes.getOrElse(index) { MscsSize(0f, 0f) }, reference, density)
        resolved[index] = rect
        return rect
    }
    return specs.indices.map { resolve(it, HashSet()) }
}

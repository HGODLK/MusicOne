package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.musicone.motionLerp
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostElementStyle
import kotlin.math.roundToInt

/** 文字里可以直接在图层染色、不必逐档重组的类型。 */
private val MSCS_FADE_TEXT = setOf("title", "artist", "text", "time", "quality", "audioInfo")

/** 只在拖动开始或布局改变时解析两端。进度不进入场景键，也不写回页面开关。 */
internal class MscsPreview(
    private val travelOf: () -> MscsTravel?,
    private val fallbackProgress: Float,
    val off: MscsElementSpec?,
    val on: MscsElementSpec?,
) {
    private val type = (off ?: on)?.type
    /** 预览所属的手势；手势结束后由提供方决定是否保留最后一次。 */
    val travel: MscsTravel? get() = travelOf()
    /** 歌词窗口有自己的进度，其余元素共用一个。 */
    val progress: Float get() = travelOf()?.let { if (type == "lyrics") it.lyrics else it.progress } ?: fallbackProgress
    /** 位置和大小用的进度：作者调出来的弹簧收尾会冲过两端，外观仍收在两端之间。 */
    val motion: Float get() = travelOf()?.let { if (type == "lyrics") it.lyricsMotion else it.motion } ?: fallbackProgress
    val presence get() = when {
        off == null -> progress
        on == null -> 1f - progress
        else -> 1f
    }
    val changesVisibility get() = off == null || on == null
    /** 两端字号都写明的单行文字，拖动途中只缩放已经排好的字。 */
    val scalesText = off?.style?.fontSize != null && on?.style?.fontSize != null && off.singleLine()
    /** 单色文字或图片染色：在图层里连续插值，不触发重组。 */
    private val textFade = off != null && on != null && type in MSCS_FADE_TEXT && off.style.color != null &&
        on.style.color != null && off.style.color != on.style.color && off.style.background == null &&
        on.style.background == null && off.extras?.icons == null && on.extras?.icons == null &&
        off.extras?.shadow == null && on.extras?.shadow == null && off.extras?.mask == null && on.extras?.mask == null
    private val tintFade = off != null && on != null && type == "image" && off.extras != null && on.extras != null &&
        off.extras.tint != null && on.extras.tint != null && off.extras.tint != on.extras.tint &&
        off.extras.icons == null && on.extras.icons == null && off.extras.asset != null &&
        off.extras.asset != MSCS_COVER_ASSET && on.extras.asset != MSCS_COVER_ASSET
    val fadeColor: Boolean get() = textFade || tintFade
    val fadesImage: Boolean get() = tintFade
    /** 是否因为两端外观变化需要重组；纯字号缩放、封面圆角阴影和歌词位置都不触发。 */
    val recomposesFace: Boolean get() = changesFace || changesColor || changesShape
    /** 进度条圆环/竖向条的粗细改成绘制期数值，不再触发重组。 */
    val thicknessLive = off != null && on != null && type in setOf("progress", "volume") &&
        (off.extras?.ring != null || off.extras?.verticalProgress != null)
    /** 两端外观是否需要切换；纯字号缩放、封面圆角阴影与歌词位置都不算。 */
    val changesFace = off != null && on != null && faceSignature(off) != faceSignature(on)
    /** 退回分档插值的颜色变化；单色文字/图片染色与封面阴影不在此列。 */
    val changesColor = off != null && on != null && fallbackColor(off, on)
    /** 只有多行字号与图标尺寸这类无法用图层表达的连续量仍随进度重组。 */
    val changesShape = off != null && on != null && (
        off.style.fontSize != on.style.fontSize && !scalesText ||
            off.style.iconSize != on.style.iconSize ||
            (off.style.thickness ?: (if (off.extras?.verticalProgress != null) 3f else 5f)) !=
                (on.style.thickness ?: (if (on.extras?.verticalProgress != null) 3f else 5f)) && !thicknessLive)

    /** 绘制期连续插值的染色；不是单色或两端颜色不完整时为空。 */
    fun fadeColorAt(): Color? {
        if (!fadeColor || off == null || on == null) return null
        return if (tintFade) lerp(requireNotNull(off.extras?.tint), requireNotNull(on.extras?.tint), progress)
        else lerp(requireNotNull(off.style.color), requireNotNull(on.style.color), progress)
    }

    /** 进度条粗细的目标值（dp，未按图层缩放折算）；两端相同时不读取进度。 */
    fun thicknessAt(): Float? {
        if (!thicknessLive || off == null || on == null) return null
        val fallback = if (off.extras?.verticalProgress != null || on.extras?.verticalProgress != null) 3f else 5f
        val from = off.style.thickness ?: fallback
        val to = on.style.thickness ?: fallback
        return if (from == to) from else motionLerp(from, to, progress)
    }

    /** 拖动阴影按进度连续插值，与旧的压暗公式一致；只用于封面。 */
    fun shadowAt(): MscsShadow? {
        if (off == null || on == null) return (off ?: on)?.extras?.shadow
        val left = off.extras
        val right = on.extras
        if (left?.shadow == right?.shadow) return left?.shadow
        val fallback = left?.shadow ?: right?.shadow ?: return null
        val p = progress
        val x = left?.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        val y = right?.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        return MscsShadow(motionLerp(x.radiusDp, y.radiusDp, p), lerp(x.color, y.color, p),
            motionLerp(x.dxDp, y.dxDp, p), motionLerp(x.dyDp, y.dyDp, p))
    }

    /** 重组用的进度：只变字号等图层缩放项时整段拖动不重组；离散外观只在过半时切一次。 */
    val faceProgress get() = when {
        !changesFace && !changesColor && !changesShape -> Float.NaN
        changesShape -> progress
        changesColor -> (progress * COLOR_STEPS).roundToInt() / COLOR_STEPS
        else -> if (progress < .5f) 0f else 1f
    }

    /** 连续插值颜色与手绘尺寸项由放置/绘制阶段处理，离散外观只比较其余字段。 */
    private data class FaceSignature(val style: HostElementStyle, val extras: MscsElementExtras?)

    private fun faceSignature(spec: MscsElementSpec): FaceSignature {
        val extras = spec.extras?.let { it.copy(
            children = emptyList(), activeStates = emptyList(), rotate = 0f, scaleX = 1f, scaleY = 1f,
            shadow = null, borderDp = 0f, borderColor = null, tint = null,
            cover = it.cover?.copy(neighborScale = 1f, neighborOpacity = 1f, gapDp = 0f),
        ) }
        val style = spec.style.copy(
            color = null, activeColor = null, background = null, trackColor = null,
            fontSize = if (scalesText) 0f else spec.style.fontSize,
            corner = null, circle = false,
            thickness = if (thicknessLive) null else spec.style.thickness,
            lyrics = if (spec.type == "lyrics") spec.style.lyrics?.copy(position = 0f) else spec.style.lyrics,
        )
        return FaceSignature(style, extras)
    }

    private fun fallbackColor(a: MscsElementSpec, b: MscsElementSpec): Boolean {
        if (a.style.color != b.style.color && !textFade) return true
        if (a.style.activeColor != b.style.activeColor) return true
        if (a.style.background != b.style.background) return true
        if (a.style.trackColor != b.style.trackColor) return true
        if (a.extras?.tint != b.extras?.tint && !tintFade) return true
        if (a.extras?.borderColor != b.extras?.borderColor) return true
        if (type != "artwork" && a.extras?.shadow != b.extras?.shadow) return true
        return false
    }

    /** 图层阶段读取的数值，跟着手指连续变化。 */
    fun mix(overshoot: Boolean = false, of: (MscsElementSpec) -> Float): Float = when {
        off == null -> of(requireNotNull(on))
        on == null -> of(off)
        else -> motionLerp(of(off), of(on), if (overshoot) motion else progress)
    }

    private companion object { const val COLOR_STEPS = 32f }
}

internal fun mscsPreviewElements(off: List<MscsRenderElement>, on: List<MscsRenderElement>, travel: MscsTravel,
    order: List<String>): List<MscsRenderElement> =
    mscsPreviewElements(off, on, { travel }, travel.progress, order)

/** 复用缓存时手势对象可能变化，进度每次从页面当前拖动里取。 */
internal fun mscsPreviewElements(off: List<MscsRenderElement>, on: List<MscsRenderElement>,
    travelOf: () -> MscsTravel?, fallbackProgress: Float, order: List<String>): List<MscsRenderElement> {
    val before = off.associateBy { it.spec.id }
    val after = on.associateBy { it.spec.id }
    val used = HashSet<PlayerSharedElement>()
    val shared = if (travelOf()?.original == true) after else before
    return order.mapNotNull { id ->
        val a = before[id]?.spec
        val b = after[id]?.spec
        val base = (if (travelOf()?.original == true) b else a) ?: a ?: b ?: return@mapNotNull null
        val extra = requireNotNull(base.extras)
        val children = if (base.type == "group" && a != null && b != null) {
            val left = a.extras!!.children.map { MscsRenderElement(it, null) }
            val right = b.extras!!.children.map { MscsRenderElement(it, null) }
            mscsPreviewElements(left, right, travelOf, fallbackProgress, (left + right).map { it.spec.id }.distinct())
                .map { it.spec }
        } else extra.children
        val preview = MscsPreview(travelOf, fallbackProgress, a, b)
        val identity = shared[id]?.shared?.takeIf { used.add(it) }
        MscsRenderElement(base.copy(extras = extra.copy(preview = preview, children = children)), identity)
    }
}

/** 文本和素材按中点换源；可插值的外观直接跟随手指，不再套一层追赶动画。 */
internal fun mscsPreviewFace(base: MscsElementSpec, p: Float): MscsElementSpec {
    val extras = base.extras ?: return base
    val preview = extras.preview ?: return base
    if (p.isNaN()) return base
    val a = requireNotNull(preview.off)
    val b = requireNotNull(preview.on)
    val left = requireNotNull(a.extras)
    val right = requireNotNull(b.extras)
    fun mix(x: Float, y: Float) = motionLerp(x, y, p)
    fun number(x: Float?, y: Float?) = if (x != null && y != null) mix(x, y) else if (p < .5f) x else y
    fun color(x: Color?, y: Color?) = when {
        x != null && y != null -> lerp(x, y, p)
        x != null -> x.copy(alpha = x.alpha * (1f - p))
        y != null -> y.copy(alpha = y.alpha * p)
        else -> null
    }
    val shadow = (left.shadow ?: right.shadow)?.let { fallback ->
        val x = left.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        val y = right.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        MscsShadow(mix(x.radiusDp, y.radiusDp), lerp(x.color, y.color, p), mix(x.dxDp, y.dxDp), mix(x.dyDp, y.dyDp))
    }
    val s = a.style
    val t = b.style
    val corner = if (base.type == "artwork") 16f else 0f
    val style = (if (p < .5f) s else t).copy(color = color(s.color, t.color), activeColor = color(s.activeColor, t.activeColor),
        background = color(s.background, t.background), trackColor = color(s.trackColor, t.trackColor),
        corner = mix(s.corner ?: corner, t.corner ?: corner), iconSize = number(s.iconSize, t.iconSize),
        thickness = number(s.thickness, t.thickness), fontSize = if (preview.scalesText) base.style.fontSize else number(s.fontSize, t.fontSize))
    val face = (if (p < .5f) left else right).copy(preview = preview, children = extras.children,
        rotate = mix(left.rotate, right.rotate), scaleX = mix(left.scaleX, right.scaleX), scaleY = mix(left.scaleY, right.scaleY),
        pivot = androidx.compose.ui.geometry.lerp(left.pivot, right.pivot, p), shadow = shadow,
        borderDp = mix(left.borderDp, right.borderDp), borderColor = color(left.borderColor, right.borderColor),
        tint = color(left.tint, right.tint))
    return base.copy(style = style, opacity = mix(a.opacity, b.opacity), blurDp = mix(a.blurDp, b.blurDp), extras = face)
}

/** 这一端的字号是眼前排版字号的多少倍；不按缩放处理的文字恒为 1。 */
internal fun mscsFontRatio(end: MscsElementSpec, base: MscsElementSpec): Float {
    if (base.extras?.preview?.scalesText != true) return 1f
    return (end.style.fontSize ?: return 1f) / (base.style.fontSize ?: return 1f)
}

/** 拖动某一端的 stack 排版；[natural] 的第二个参数是这一端的元素。 */
internal fun mscsEndpointStacks(specs: List<MscsElementSpec>, density: Float, open: Boolean,
    natural: (Int, MscsElementSpec, Float, Float) -> MscsSize): MscsStackLayout? {
    if (specs.none { it.stack != null }) return null
    val ends = specs.map { it.endpoint(open) }
    return mscsStackLayout(ends, density) { i, width, height -> natural(i, requireNotNull(ends[i]), width, height) }
}

/** 分别解析两套参照关系；布局阶段只算端点，连续进度留给放置图层。 */
internal fun mscsPreviewRects(specs: List<MscsElementSpec>, base: MscsRect, density: Float, open: Boolean,
    screen: (String?) -> MscsRect? = { null }, stacks: MscsStackLayout? = null,
    measured: (Int) -> MscsSize): Map<String, Rect> {
    val slots = HashMap<String, MscsRect>()
    val result = HashMap<String, Rect>()
    for (i in mscsDependencyOrder(specs)) {
        val preview = specs[i].extras?.preview ?: continue
        val s = (if (open) preview.on else preview.off) ?: continue
        val onScreen = screen(s.relativeTo)
        val ref = slots[s.relativeTo] ?: onScreen ?: base
        val limit = if (onScreen == null) Size(base.width, base.height) else Size(MSCS_MAX_SIZE_DP.toFloat() * density, MSCS_MAX_SIZE_DP.toFloat() * density)
        if (s.stack != null) {
            val box = (if (s.flow != null) stacks?.slot(i) else stacks?.solve(i, ref, limit.width, limit.height)) ?: ref
            slots[s.id] = box
            result[s.id] = Rect(box.left, box.top, box.right, box.bottom)
            continue
        }
        val flowed = if (s.flow == null) null else stacks?.slot(i)
        val ratio0 = mscsFontRatio(s, specs[i])
        val natural = measured(i).let { MscsSize(it.width * ratio0, it.height * ratio0) }
        val own = if (flowed != null) null else mscsOwnSize(s, ref.width, ref.height, limit.width.roundToInt(), limit.height.roundToInt(), density)
        val ownWidth = flowed?.width ?: own?.width?.toFloat()
        val ownHeight = flowed?.height ?: own?.height?.toFloat()
        // 图片只写了一边时，另一边按原比例跟着变。
        val ratio = if (s.type != "image" || natural.width <= 0f || natural.height <= 0f) null else natural.height / natural.width
        val width = ownWidth ?: if (ratio != null && ownHeight != null) ownHeight / ratio else natural.width
        val height = ownHeight ?: if (ratio != null && ownWidth != null) ownWidth * ratio else natural.height
        val slot = flowed ?: mscsElementRect(s, MscsSize(width, height), ref, density)
        slots[s.id] = slot
        val side = if (s.type == "artwork" && s.style.circle) minOf(width, height) else null
        val w = side ?: if (s.wrapsText()) minOf(natural.width, width) else width
        val h = side ?: if (s.wrapsText()) natural.height else height
        val align = if (s.wrapsText()) (s.style.align ?: HostElementAlign.LEFT).fraction else .5f
        val x = slot.left + (width - w) * align
        val y = slot.top + (height - h) / 2f
        result[s.id] = mscsRestingRect(s, Rect(x, y, x + w, y + h))
    }
    return result
}

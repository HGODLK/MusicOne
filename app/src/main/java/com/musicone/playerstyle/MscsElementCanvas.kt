package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.PlayerScreenCutout
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.musicone.ExperiencePreferences
import com.musicone.LocalPhonePlayerRotation
import com.musicone.contentReveal
import com.musicone.motionLerp
import com.musicone.musicMotion
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostTurnElement
import com.musicone.sourceintegration.LocalHostElementSelfClip
import com.musicone.sourceintegration.LocalHostElementStyle
import com.musicone.sourceintegration.LocalHostElementTurnKey
import com.musicone.sourceintegration.hostInputGate
import kotlin.math.abs
import kotlin.math.roundToInt

/** 这些元素内部各部分分别转向，外层不再套一次。 */
internal val MSCS_SELF_TURNING = setOf("controls", "progress", "time", "lyrics")

/** 文字按内容宽度摆放，对齐、飞入和转向都以真实文字为准，而不是整条槽位。 */
internal fun MscsElementSpec.wrapsText() = type == "title" || type == "artist" || type == "text"

/** 放不下时会滚动的单行文字：换状态时可见宽度要连续变化。 */
internal fun MscsElementSpec.singleLine() = !style.vertical &&
    (type == "title" || type == "artist" || type == "text" && (extras?.maxLines ?: 1) == 1)

/** 只有一层画面的元素半透明时直接调淡，不进离屏图层，移到框外的部分才不会被切掉。 */
internal fun MscsElementSpec.fadesInPlace() = type == "video" || type == "image" || type == "shape" || extras?.shadow != null ||
    extras?.preview?.let { it.off?.extras?.shadow != null || it.on?.extras?.shadow != null } == true

/** 差不到一像素就算放得下，避免动画收尾时多出一次柔化。 */
internal fun mscsLineWindow(visible: Float, natural: Int): Int =
    if (visible >= natural - 1f) natural else visible.roundToInt().coerceAtLeast(0)

/** 画布输入打包成稳定对象：父级因场景更新重组时，未变化的画布可直接跳过重组与重测。 */
@Stable
internal class MscsCanvasInput(val context: PlayerPageContext, val components: PlayerPageComponents,
    val ink: Color, val env: MscsEnvironment?)

/**
 * 整页元素画布：测量与锚点定位在同一轮完成，安全区只作为布局参照。
 * 离场元素按旧朝向停在原处，与新布局共用一套节点，不重建状态。
 */
@Composable
internal fun MscsElementCanvas(stage: MscsTurnStage, rotation: Int, input: MscsCanvasInput, nested: Boolean = false,
    outerHand: MscsHandBox? = null) {
    val nodes = stage.nodes
    if (nodes.isEmpty()) return
    val context = input.context
    val components = input.components
    val ink = input.ink
    val env = input.env
    val fixed = LocalMscsFixedHost.current
    // 分组里的坐标以分组自己的框为准，不再避让一次。
    val insets = if (nested) PlayerPageInsets(0.dp, 0.dp, 0.dp, 0.dp) else context.safeDrawingInsets
    // 场景在顶层统一提供播放键，分组内的播控行也只画两侧。
    val separatePlay = nested || nodes.any { it.departure == null && it.element.spec.type == "playPause" }
    val handBoxes = remember(nodes) { nodes.associate { it.key to MscsHandBox() } }
    val lineWindows = remember(nodes) { nodes.associate { it.key to mutableIntStateOf(-1) } }
    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            nodes.forEach { node ->
                // 键稳定，同一元素在横竖屏布局重排时复用组合状态与共享元素身份。
                key(node.key) {
                    CompositionLocalProvider(
                        LocalPhonePlayerRotation provides (node.departure?.rotation ?: rotation),
                        LocalMscsHandBox provides handBoxes[node.key],
                        LocalMscsLineWindow provides lineWindows[node.key],
                    ) {
                        MscsSelfMeasureBox(handBoxes[node.key], if (fixed == null) Modifier
                            else Modifier.testTag(MSCS_ELEMENT_TAG + node.element.spec.id)) {
                            // stack 只占一个位置，没有画面。
                            if (node.element.spec.stack != null) Box(Modifier)
                            else if (env != null && node.element.spec.extras != null)
                                MscsExtendedNode(node, stage, ink, env, components, separatePlay, nested)
                            else MscsElementNode(node, ink, context, components, separatePlay)
                        }
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val frameWidth = constraints.maxWidth.coerceAtLeast(0)
        val frameHeight = constraints.maxHeight.coerceAtLeast(0)
        val page = Size(frameWidth.toFloat(), frameHeight.toFloat())
        val base = mscsContentArea(insets.left.toPx(), insets.top.toPx(), insets.right.toPx(), insets.bottom.toPx(),
            if (nested) 0 else rotation, page)
        fun screen(name: String?) = if (nested) null else mscsScreenReference(name, if (fixed == null) PlayerScreenCutout.bounds else fixed.cutout, rotation, page)
        val maxWidth = base.width.roundToInt()
        val maxHeight = base.height.roundToInt()
        val placeables = arrayOfNulls<Placeable>(nodes.size)
        val lefts = FloatArray(nodes.size)
        val tops = FloatArray(nodes.size)
        // 状态切换途中的缩放与可见范围；静止时为 1 和空。
        val scales = FloatArray(nodes.size) { 1f }
        val windows = arrayOfNulls<Rect>(nodes.size)
        val current = nodes.indices.filter { nodes[it].departure == null }
        val positionOf = IntArray(nodes.size) { -1 }
        current.forEachIndexed { position, index -> positionOf[index] = position }
        // 拖动途中大小会变的元素，等两端都算出来以后按固定约束测量一次。
        val deferred = ArrayList<Int>()
        // 拖动途中可见宽度或字号会变的单行文字，先记下整行的自然大小。
        val lines = HashMap<Int, MscsSize>()
        val kinds = arrayOfNulls<MscsHandKind>(nodes.size)
        val dragging = stage.epochNow?.preview == true
        val specs = current.map { nodes[it].element.spec }
        val rects = arrayOfNulls<MscsRect>(specs.size)
        val indexById = HashMap<String, Int>()
        specs.forEachIndexed { index, spec -> if (spec.id !in indexById) indexById[spec.id] = index }
        val natural = MscsNaturalSizes(specs) { measurables[current[it]] }
        // 拖动时先按手势开始的那一端排；只在另一端出现的元素用另一端的结果。
        val fromOpen = dragging && specs.firstNotNullOfOrNull { it.extras?.preview?.travel }?.original == true
        val stacks = mscsEndpointStacks(specs, density, fromOpen, natural::of)
        val otherStacks = if (dragging) mscsEndpointStacks(specs, density, !fromOpen, natural::of) else null
        for (position in mscsDependencyOrder(specs)) {
            val spec = specs[position]
            val parent = spec.relativeTo?.let(indexById::get)?.takeIf { it != position }
            val onScreen = screen(spec.relativeTo)
            val reference = parent?.let { rects[it] } ?: onScreen ?: base
            val limitWidth = if (onScreen == null) maxWidth else MSCS_MAX_SIZE_DP.dp.roundToPx()
            val limitHeight = if (onScreen == null) maxHeight else MSCS_MAX_SIZE_DP.dp.roundToPx()
            // 共享目标必须保持非零量测尺寸，否则开合编排会判定目标缺失并超时失败。
            val minimum = if (nodes[current[position]].element.shared != null) 1 else 0
            if (spec.stack != null) {
                if (spec.flow == null) for (layout in listOfNotNull(stacks, otherStacks)) if (layout.has(position))
                    layout.solve(position, reference, limitWidth.toFloat(), limitHeight.toFloat())
                rects[position] = stacks?.slot(position) ?: otherStacks?.slot(position)
                continue
            }
            val flowed = if (spec.flow == null) null else stacks?.slot(position) ?: otherStacks?.slot(position)
            fun slotOf(width: Float, height: Float) = flowed ?: mscsElementRect(spec, MscsSize(width, height), reference, density)
            val own = if (flowed != null) null else mscsOwnSize(spec, reference.width, reference.height, limitWidth, limitHeight, density)
            // stack 已经定好大小；按内容撑开的图片、按钮行沿用排版时的那次测量，只有文字按分到的框重新排。
            val width = (if (flowed == null) own?.width
                else flowed.width.roundToInt().takeIf { spec.sizedWidth || spec.wrapsText() })?.coerceAtLeast(minimum)
            val height = (if (flowed == null) own?.height
                else flowed.height.roundToInt().takeIf { spec.sizedHeight || spec.wrapsText() })?.coerceAtLeast(minimum)
            // 圆形封面取槽位短边，飞入途中也是正圆。
            val side = if (spec.type == "artwork" && spec.style.circle && width != null && height != null)
                minOf(width, height) else null
            val loose = spec.wrapsText()
            val index = current[position]
            val alignment = if (loose) (spec.style.align ?: HostElementAlign.LEFT).fraction else .5f
            val key = nodes[index].key
            if (spec.type == "lyrics" && spec.extras != null) stage.lyricExtent(key).let {
                it.width = width ?: maxWidth
                it.height = mscsLyricListHeight(spec.extras.extents,
                    spec.flow?.let { flow -> (stacks?.content(flow.stack) ?: otherStacks?.content(flow.stack))?.height } ?: reference.height,
                    maxHeight, density)
            }
            if (dragging && width != null && height != null && spec.resizesInHand()) {
                rects[position] = slotOf(width.toFloat(), height.toFloat())
                deferred += index
                continue
            }
            val morph = if (spec.extras == null || dragging && spec.extras.preview != null) null else stage.morph(key)
            val transition = { mscsTransition<Rect>(stage.timing(key)) }
            if (morph != null && width != null && height != null && (spec.type in MSCS_RESIZING || spec.type == "lyrics")) {
                // 尺寸明确的元素按眼前大小重新测量，图片和圆角在变大变小途中都是准的。
                val slot = slotOf(width.toFloat(), height.toFloat())
                rects[position] = slot
                val w = (side ?: width).toFloat()
                val h = (side ?: height).toFloat()
                val left = slot.left + (slot.width - w) / 2f
                val top = slot.top + (slot.height - h) / 2f
                val shown = morph.place(mscsRestingRect(spec, Rect(left, top, left + w, top + h)), stage.generation, transition)
                placeables[index] = measurables[index].measure(Constraints.fixed(
                    shown.width.roundToInt().coerceAtLeast(minimum), shown.height.roundToInt().coerceAtLeast(minimum)))
                lefts[index] = shown.left
                tops[index] = shown.top
                continue
            }
            if (spec.extras != null && width != null && spec.singleLine()) {
                val item = measurables[index]
                val tall = item.maxIntrinsicHeight(Constraints.Infinity).let { if (height == null) it else minOf(it, height) }
                val whole = item.maxIntrinsicWidth(Constraints.Infinity)
                if (tall > 0 && whole > 0) {
                    val slot = slotOf(width.toFloat(), (height ?: tall).toFloat())
                    rects[position] = slot
                    val preview = spec.extras.preview
                    if (dragging && preview != null && !preview.changesVisibility) {
                        lines[index] = MscsSize(whole.toFloat(), tall.toFloat())
                        continue
                    }
                    val w = minOf(whole, width).toFloat()
                    val left = slot.left + (slot.width - w) * alignment
                    val top = slot.top + (slot.height - tall) / 2f
                    val box = Rect(left, top, left + w, top + tall)
                    val shown = morph?.place(box, stage.generation, transition) ?: box
                    val scale = (shown.height / tall).coerceAtLeast(.01f)
                    val placeable = item.measure(Constraints(maxWidth = mscsLineWindow(shown.width / scale, whole)
                        .coerceAtLeast(minimum), maxHeight = height ?: maxHeight))
                    placeables[index] = placeable
                    scales[index] = scale
                    lefts[index] = shown.left + (shown.width - placeable.width * scale) * alignment
                    tops[index] = shown.top
                    continue
                }
            }
            val placeable = natural.measured(position) ?: measurables[index].measure(
                if (spec.limits == null) Constraints(
                    minWidth = if (loose) 0 else side ?: width ?: 0, maxWidth = side ?: width ?: maxWidth,
                    minHeight = if (loose) 0 else side ?: height ?: 0, maxHeight = side ?: height ?: maxHeight)
                else mscsLimitedConstraints(spec.limits, density, side ?: width, side ?: height, maxWidth, maxHeight, loose))
            val slot = slotOf((width ?: placeable.width).toFloat(), (height ?: placeable.height).toFloat())
            rects[position] = slot
            placeables[index] = placeable
            lefts[index] = slot.left + (slot.width - placeable.width) * alignment
            tops[index] = slot.top + (slot.height - placeable.height) / 2f
            if (morph == null || placeable.width == 0 || placeable.height == 0) continue
            val target = Rect(lefts[index], tops[index], lefts[index] + placeable.width, tops[index] + placeable.height)
            val shown = morph.place(target, stage.generation, transition)
            if (shown == target) continue
            if (spec.type == "queueList") {
                // 内容按最终大小排好，只有可见范围在变。
                lefts[index] = shown.left
                tops[index] = shown.top
                windows[index] = shown.translate(-lefts[index], -tops[index])
            } else {
                val scale = (shown.height / target.height).coerceAtLeast(.01f)
                scales[index] = scale
                lefts[index] = shown.left + (shown.width - target.width * scale) * alignment
                tops[index] = shown.top
            }
        }
        nodes.forEachIndexed { index, node ->
            val departure = node.departure ?: return@forEachIndexed
            placeables[index] = measurables[index].measure(Constraints.fixed(departure.width, departure.height))
            val (left, top) = mscsDepartedOrigin(departure, rotation, frameWidth.toFloat(), frameHeight.toFloat())
            lefts[index] = left
            tops[index] = top
        }
        fun endpoint(open: Boolean) = if (!dragging) emptyMap() else
            mscsPreviewRects(specs, base, density, open, ::screen, mscsEndpointStacks(specs, density, open, natural::of)) { i ->
                lines[current[i]]?.let { return@mscsPreviewRects it }
                val item = placeables[current[i]]
                MscsSize(item?.width?.toFloat() ?: 0f, item?.height?.toFloat() ?: 0f)
            }
        val held = HashMap<Int, MscsHandSize>()
        val closed = endpoint(false)
        val opened = endpoint(true)
        fun fontRatios(spec: MscsElementSpec): Pair<Float, Float> {
            val preview = spec.extras?.preview
            if (preview?.scalesText != true) return 1f to 1f
            val from = preview.off?.let { mscsFontRatio(it, spec) } ?: 1f
            val to = preview.on?.let { mscsFontRatio(it, spec) } ?: 1f
            return from to to
        }
        fun fontScale(spec: MscsElementSpec): Float {
            val preview = spec.extras?.preview ?: return 1f
            if (!preview.scalesText) return 1f
            val (from, to) = fontRatios(spec)
            return if (from == to) from else motionLerp(from, to, preview.motion)
        }
        lines.forEach { (index, natural) ->
            val node = nodes[index]
            val spec = node.element.spec
            val a = closed[spec.id] ?: opened.getValue(spec.id)
            val b = opened[spec.id] ?: a
            val (fromRatio, toRatio) = fontRatios(spec)
            val naturalInt = natural.width.roundToInt()
            val window = mscsLineMeasureWindow(a.width, b.width, fromRatio, toRatio, naturalInt)
            val minimum = if (node.element.shared != null) 1 else 0
            placeables[index] = measurables[index].measure(Constraints(
                maxWidth = window.coerceAtLeast(minimum), maxHeight = maxHeight))
            lefts[index] = a.left
            tops[index] = a.top
        }
        // 这次不再参加的元素才清空，其余沿用，避免先清后写惊动整棵子树。
        nodes.forEachIndexed { index, node -> if (index !in deferred) handBoxes[node.key]?.reset() }
        // 大小会变的元素只按两端固定约束测一次，进度留给放置、图层与绘制阶段。
        deferred.forEach { index ->
            val node = nodes[index]
            val spec = node.element.spec
            val preview = spec.extras?.preview
            val a = closed[spec.id] ?: opened[spec.id] ?: return@forEach
            val b = opened[spec.id] ?: a
            val kind = mscsDeferredKind(spec, a, b, stage.handoffActive)
            kinds[index] = kind
            val minimum = if (node.element.shared != null) 1 else 0
            val residual = if (stage.handoffActive) ({ stage.morphOrNull(node.key)?.residual() ?: Rect.Zero }) else null
            val box = handBoxes[node.key]
            if (preview == null || kind != MscsHandKind.SELF && kind != MscsHandKind.GROUP) box?.reset()
            // 接管残差要赶在内容测量之前算好，否则打断待机的第一帧尺寸会跳；这里不登记进度读取。
            if (preview != null && stage.handoffActive) Snapshot.withoutReadObservation {
                stage.morph(node.key).handoff(androidx.compose.ui.geometry.lerp(a, b, preview.motion),
                    stage.handoffGeneration, { mscsTransition(stage.timing(node.key)) })
            }
            fun fixedMeasure(w: Int, h: Int) {
                placeables[index] = measurables[index].measure(Constraints.fixed(
                    w.coerceAtLeast(minimum), h.coerceAtLeast(minimum)))
            }
            when (kind) {
                MscsHandKind.ARTWORK, MscsHandKind.UNIFORM -> {
                    val large = if (a.width >= b.width) a else b
                    fixedMeasure(large.width.roundToInt().coerceAtLeast(1), large.height.roundToInt().coerceAtLeast(1))
                    val measured = placeables[index] ?: return@forEach
                    val legacy = kind == MscsHandKind.ARTWORK
                    held[index] = MscsHandSize(a.width, a.height, b.width, b.height,
                        measured.width.toFloat().coerceAtLeast(1f), measured.height.toFloat().coerceAtLeast(1f),
                        uniform = legacy, rounded = !legacy, residual = if (legacy) null else residual)
                }
                MscsHandKind.SELF, MscsHandKind.GROUP -> {
                    val lw = maxOf(a.width.roundToInt(), b.width.roundToInt()).coerceAtLeast(minimum)
                    val lh = maxOf(a.height.roundToInt(), b.height.roundToInt()).coerceAtLeast(minimum)
                    if (preview != null) box?.set(preview, a.size, b.size,
                        if (kind == MscsHandKind.SELF) MscsHandBoxMode.SELF else MscsHandBoxMode.GROUP, residual)
                    fixedMeasure(lw, lh)
                }
                MscsHandKind.NONE -> {
                    fixedMeasure(a.width.roundToInt().coerceAtLeast(minimum), a.height.roundToInt().coerceAtLeast(minimum))
                }
            }
            lefts[index] = a.left
            tops[index] = a.top
        }
        nodes.forEachIndexed { index, node -> if (node.departure == null) stage.hold(node.key, held[index]) }
        layout(frameWidth, frameHeight) {
            // 歌词走多远，手指就要划多远：两端都有歌词时取当前句与窗口上沿里移动较大的，只在一端出现时取窗口高度。
            if (dragging) specs.firstOrNull { it.type == "lyrics" && it.extras?.preview != null }?.let { spec ->
                val preview = spec.extras!!.preview!!
                val a = closed[spec.id]
                val b = opened[spec.id]
                fun line(rect: Rect, of: MscsElementSpec?) = rect.top + rect.height * (of?.style?.lyrics?.position ?: MSCS_LYRIC_FOCUS)
                val distance = if (a != null && b != null) maxOf(abs(a.top - b.top), abs(line(a, preview.off) - line(b, preview.on)))
                    else (a ?: b)?.height ?: 0f
                // 几乎不动的歌词量不出行程，沿用默认值；同时传入页面高度，供竖屏封面沿用宿主页同款从容行程。
                if (distance >= 48.dp.toPx()) preview.travel?.fit(
                    distance.coerceIn(96.dp.toPx(), maxOf(96.dp.toPx(), base.height * 1.15f)),
                    pageHeightPx = base.height,
                )
            }
            // 非等比分组按目标框重新摆子元素位置，子元素尺寸保持自己的 dp，不拉伸图标。
            val groupTarget = if (nested) outerHand?.takeIf { it.mode == MscsHandBoxMode.GROUP }?.targetSize() else null
            val groupDesiredRects: Array<Rect?>?
            val groupDesiredSizes: Array<Size>?
            if (groupTarget != null && groupTarget.width > 0f && groupTarget.height > 0f) {
                val measured = current.map { index ->
                    placeables[index]?.let { Size(it.width.toFloat(), it.height.toFloat()) } ?: Size.Zero
                }
                val layouts = mscsGroupChildLayouts(specs, measured, groupTarget.width, groupTarget.height, density)
                groupDesiredRects = Array(specs.size) { pos ->
                    layouts[pos].let { Rect(it.left, it.top, it.left + it.width, it.top + it.height) }
                }
                groupDesiredSizes = Array(specs.size) { pos -> Size(layouts[pos].width, layouts[pos].height) }
            } else {
                groupDesiredRects = null
                groupDesiredSizes = null
            }
            // 允许布局声明的元素部分越出安全区，保持与宿主原生播放页一致的沉浸定位能力。
            nodes.forEachIndexed { index, node ->
                val placeable = placeables[index] ?: return@forEachIndexed
                val x = lefts[index].roundToInt()
                val y = tops[index].roundToInt()
                val scale = scales[index]
                val window = windows[index]
                val spec = node.element.spec
                val preview = spec.extras?.preview?.takeIf { node.departure == null }
                val from = closed[spec.id]
                val to = opened[spec.id]
                val line = index in lines
                val natural = lines[index]
                val hand = held[index]
                val kind = kinds[index]
                val morph = if (stage.handoffActive && spec.extras != null && node.departure == null) stage.morph(node.key) else null
                val a = from ?: to
                val b = to ?: a
                // 单行文字与固定尺寸元素仍在这里衔接起步残差，但只在放置阶段读取进度。
                var residual = Rect.Zero
                if (preview != null && a != null && b != null && morph != null) {
                    val rawStart = androidx.compose.ui.geometry.lerp(a, b, preview.motion)
                    if (line) morph.handoff(rawStart, stage.handoffGeneration, {
                        mscsTransition(stage.timing(node.key))
                    }, positionOnly = true)
                    else if (index in deferred) morph.handoff(rawStart, stage.handoffGeneration, {
                        mscsTransition(stage.timing(node.key))
                    })
                    residual = morph.residual()
                }
                val pv = preview
                val groupPos = if (groupTarget != null && !line && (kind == null || kind == MscsHandKind.NONE))
                    positionOf[index] else -1
                val groupRect = groupDesiredRects?.getOrNull(groupPos)?.takeIf { groupPos >= 0 }
                val groupSize = groupDesiredSizes?.getOrNull(groupPos)?.takeIf { groupPos >= 0 }
                val moving = pv != null && a != null && b != null &&
                    (pv.changesVisibility || from != to || line || residual != Rect.Zero || groupRect != null ||
                        index in deferred && kind != MscsHandKind.NONE)
                if (moving) {
                    val active = pv
                    val start = a
                    val end = b
                    val progress = active.motion
                    val raw = androidx.compose.ui.geometry.lerp(start, end, progress)
                    val rect = if (residual == Rect.Zero) raw else Rect(
                        raw.left + residual.left, raw.top + residual.top,
                        raw.right + residual.right, raw.bottom + residual.bottom)
                    val lineWindow = if (line && natural != null) {
                        val (fromRatio, toRatio) = fontRatios(spec)
                        mscsLineHandWindow(start.width, end.width, fromRatio, toRatio, active.progress, natural.width.roundToInt())
                    } else null
                    val targetSize = when {
                        lineWindow != null || kind == null || index !in deferred -> Size(placeable.width.toFloat(), placeable.height.toFloat())
                        kind == MscsHandKind.SELF || kind == MscsHandKind.GROUP ->
                            handBoxes[node.key]?.takeIf { it.active && it.preview === active }?.targetSize()
                                ?: Size(placeable.width.toFloat(), placeable.height.toFloat())
                        hand != null -> Size(hand.widthAt(progress).roundToInt().toFloat(), hand.heightAt(progress).roundToInt().toFloat())
                        else -> Size(placeable.width.toFloat(), placeable.height.toFloat())
                    }
                    val recordWidth = when {
                        lineWindow != null -> lineWindow
                        index in deferred && kind != MscsHandKind.ARTWORK -> targetSize.width.roundToInt()
                        else -> placeable.width
                    }
                    val recordHeight = when {
                        lineWindow != null -> placeable.height
                        index in deferred && kind != MscsHandKind.ARTWORK -> targetSize.height.roundToInt()
                        else -> placeable.height
                    }
                    if (!nested && node.departure == null) env?.live?.boxes?.get(node.element.spec.id)?.let { slot ->
                        slot.value = Rect(lefts[index] / density, tops[index] / density,
                            (lefts[index] + placeable.width) / density, (tops[index] + placeable.height) / density)
                    }
                    if (node.departure == null) stage.record(node.key, MscsPlacement(lefts[index], tops[index],
                        recordWidth, recordHeight, frameWidth.toFloat(), frameHeight.toFloat(), rotation))
                    lineWindows[node.key]?.intValue = lineWindow ?: -1
                    val boxLeft = groupRect?.left ?: rect.left
                    val boxTop = groupRect?.top ?: rect.top
                    // 首尾帧与静止布局同样取整，避免拖动前后半像素错位；途中保留浮点位移保持平滑。
                    val snap = progress == 0f || progress == 1f
                    val placeLeft = if (snap) boxLeft.roundToInt().toFloat() else boxLeft
                    val placeTop = if (snap) boxTop.roundToInt().toFloat() else boxTop
                    val targetLeft = if (snap) rect.left.roundToInt().toFloat() else rect.left
                    val targetTop = if (snap) rect.top.roundToInt().toFloat() else rect.top
                    placeable.placeWithLayer(x, y) {
                        val list = spec.type == "queueList"
                        val nativeLyrics = spec.type == "lyrics" && spec.extras.nativeEntrance()
                        alpha = if (nativeLyrics) 1f else active.presence
                        if (spec.fadesInPlace()) compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                        transformOrigin = TransformOrigin(0f, 0f)
                        if (list) {
                            translationX = targetLeft - x
                            translationY = targetTop - y
                            shape = MscsWindowShape(rect.translate(-rect.left, -rect.top))
                            clip = true
                        } else {
                            translationX = placeLeft - x
                            translationY = placeTop - y
                            when {
                                lineWindow != null -> {
                                    val lineScale = fontScale(spec)
                                    scaleX = lineScale
                                    scaleY = lineScale
                                }
                                hand != null -> {
                                    scaleX = hand.scaleX(progress)
                                    scaleY = hand.scaleY(progress)
                                }
                                groupRect != null && groupSize != null -> {
                                    scaleX = if (placeable.width > 0) groupSize.width / placeable.width else 1f
                                    scaleY = if (placeable.height > 0) groupSize.height / placeable.height else 1f
                                }
                                index in deferred && kind != null -> Unit
                                !spec.wrapsText() && placeable.width > 0 -> {
                                    val uniform = rect.width / placeable.width.toFloat()
                                    scaleX = uniform
                                    scaleY = uniform
                                }
                            }
                        }
                    }
                } else {
                    lineWindows[node.key]?.intValue = -1
                    val fading = stage.fading(node.key)
                    if (!nested && node.departure == null) env?.live?.boxes?.get(node.element.spec.id)?.let { slot ->
                        slot.value = Rect(lefts[index] / density, tops[index] / density,
                            (lefts[index] + placeable.width) / density, (tops[index] + placeable.height) / density)
                    }
                    if (node.departure == null) stage.record(node.key, MscsPlacement(lefts[index], tops[index],
                        placeable.width, placeable.height, frameWidth.toFloat(), frameHeight.toFloat(), rotation))
                    if (node.departure == null && !fading && scale == 1f && window == null) placeable.place(x, y)
                    else placeable.placeWithLayer(x, y) {
                        if (spec.fadesInPlace()) compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                        alpha = stage.alpha(node.key) ?: if (node.departure == null ||
                            spec.type == "lyrics" && spec.extras?.nativeEntrance() == true) 1f else 0f
                        rotationZ = ((node.departure?.rotation ?: rotation) - rotation).toFloat()
                        if (scale != 1f) {
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scale
                            scaleY = scale
                        }
                        if (window != null) { shape = MscsWindowShape(window); clip = true }
                    }
                }
            }
        }
    }
}

/** 尺寸直接决定画面的元素；其余元素的内容不随外框伸缩。 */
private val MSCS_RESIZING = setOf("artwork", "video", "image", "shape", "group", "progress", "volume", "favorite", "queue", "menu", "settings",
    "previous", "next", "playMode", "playPause")

/** 两端都写明了大小的元素，拖动途中按固定约束测量；文字和队列按内容排，不参加。 */
private fun MscsElementSpec.resizesInHand(): Boolean {
    val preview = extras?.preview ?: return false
    if (wrapsText() || type == "queueList") return false
    fun sized(spec: MscsElementSpec?) = spec == null || spec.sizedWidth && spec.sizedHeight
    return sized(preview.off) && sized(preview.on)
}

/** 封面的静态缩放折算进布局，开合飞行才会从缩小后的样子起飞；其余元素的缩放留在图层里。 */
internal fun mscsRestingRect(spec: MscsElementSpec, rect: Rect): Rect {
    val extras = spec.extras ?: return rect
    if (spec.type != "artwork" || extras.cover != null || extras.scaleX == 1f && extras.scaleY == 1f) return rect
    val x = rect.left + rect.width * extras.pivot.x
    val y = rect.top + rect.height * extras.pivot.y
    val sx = abs(extras.scaleX)
    val sy = abs(extras.scaleY)
    return Rect(x + (rect.left - x) * sx, y + (rect.top - y) * sy, x + (rect.right - x) * sx, y + (rect.bottom - y) * sy)
}

internal data class MscsWindowShape(private val window: Rect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Rectangle(window)
}

@Composable
private fun MscsElementNode(node: MscsStageNode, ink: Color, context: PlayerPageContext,
    components: PlayerPageComponents, separatePlay: Boolean) {
    val spec = node.element.spec
    val type = if (separatePlay && spec.type == "controls") "controlSides" else spec.type
    val lyrics = spec.type == "lyrics"
    // 歌词换色要重录整句，直接取目标颜色；其余元素与封面一起渐变。
    val style = if (lyrics) spec.style else spec.style.copy(color = animatedMscsColor(spec.style.color),
        activeColor = animatedMscsColor(spec.style.activeColor), background = animatedMscsColor(spec.style.background),
        trackColor = animatedMscsColor(spec.style.trackColor))
    CompositionLocalProvider(
        LocalContentColor provides (if (lyrics) ink else requireNotNull(animatedMscsColor(ink))),
        LocalHostElementStyle provides style,
        LocalHostElementTurnKey provides node.turnKey,
    ) {
        val layer = Modifier.mscsElementLayer(spec).mscsTouchZone(spec.type, LocalMscsRouter.current).hostInputGate(node.departure == null)
        CompositionLocalProvider(LocalHostElementSelfClip provides (node.element.shared == PlayerSharedElement.ARTWORK)) {
        val content: @Composable () -> Unit = {
            if (spec.type in MSCS_SELF_TURNING) components.Element(type, mscsElementContentModifier(spec))
            else HostTurnElement(null, uniformScale = spec.type != "artwork") {
                components.Element(type, mscsElementContentModifier(spec))
            }
        }
        val shared = node.element.shared
        if (shared != null && node.departure == null) {
            context.SharedElement(shared, layer.sizeIn(minWidth = 1.dp, minHeight = 1.dp), content)
        } else Box(layer.mscsElementReveal(context), propagateMinConstraints = true) {
            if (lyrics && context.form == PlayerPageForm.TABLET)
                MscsTabletLyricsEntrance(context, content)
            else content()
        }
        }
    }
}

/** 与经典一致：其余元素在封面、文字飞行到两成以后才开始显现，收起时按同一曲线退场。 */
internal fun Modifier.mscsElementReveal(context: PlayerPageContext): Modifier = graphicsLayer {
    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    alpha = contentReveal(context.transition.progress)
}

internal fun mscsShadowAlpha(progress: Float) = contentReveal(progress.coerceIn(0f, 1f))

/** 经典平板的歌词在页面展开后从下方升起，数据播放器沿用。 */
@Composable
internal fun MscsTabletLyricsEntrance(context: PlayerPageContext, content: @Composable () -> Unit) {
    val entrance = remember { Animatable(0f) }
    val shown by remember(context) { derivedStateOf { context.transition.interactive } }
    val hidden by remember(context) { derivedStateOf { context.transition.progress <= 0f } }
    LaunchedEffect(shown, hidden) {
        if (hidden) entrance.snapTo(0f) else if (shown) entrance.animateTo(1f, musicMotion(360))
    }
    Box(Modifier.graphicsLayer { clip = entrance.value < 1f }, propagateMinConstraints = true) {
        Box(Modifier.graphicsLayer { translationY = size.height * (1f - entrance.value) },
            propagateMinConstraints = true) { content() }
    }
}

/** 显式指定尺寸时让组件填满槽位，未指定时保持组件自身的随内容测量。 */
internal fun mscsElementContentModifier(spec: MscsElementSpec): Modifier {
    var result: Modifier = Modifier
    if (spec.wrapsText()) return result
    if (spec.sizedWidth) result = result.fillMaxWidth()
    if (spec.sizedHeight) result = result.fillMaxHeight()
    return result
}

/** 元素透明度与模糊统一走图层参数。 */
private fun Modifier.mscsElementLayer(spec: MscsElementSpec): Modifier {
    val alpha = spec.opacity.coerceIn(0f, 1f)
    var result = this
    if (alpha < 1f) result = result.graphicsLayer { this.alpha = alpha }
    val radius = spec.blurDp.coerceIn(0f, MSCS_MAX_BLUR_DP.toFloat())
    if (radius > 0f && !ExperiencePreferences.options.disableBlur) result = result.blur(radius.dp)
    return result
}

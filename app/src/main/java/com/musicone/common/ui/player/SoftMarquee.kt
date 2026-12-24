package com.musicone

import com.musicone.playerstyle.MscsWindowShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private const val MARQUEE_DELAY_MS = 1_200L
private const val MARQUEE_SPEED_DP = 30f
private const val MARQUEE_EDGE_DP = 18f
/** 放得下以后回到开头的速度；每秒走完剩余距离的这么多倍。 */
private const val MARQUEE_RETURN_RATE = 12f

/** 转屏前暂存的跑马灯快照：供宿主页重建与自定义页换宽时衔接滚动偏移和可见窗口。 */
internal data class SoftMarqueeTurnSnapshot(val text: String, val offset: Float, val content: Int, val window: Int)

/** 一轮滚动里两端各该淡多少：起点完整露出，滚出去以后才淡，下一遍的开头走到位时又恢复完整。 */
internal fun softMarqueeLeadingFade(offset: Float, distance: Float, edge: Float): Float =
    if (edge <= 0f) 0f else (minOf(offset, distance - offset) / edge).coerceIn(0f, 1f)

/** 藏起来的长度达到柔化宽度的这个比例，末端就淡到底；太大时只超出一点点的歌名会留下硬切口。 */
private const val MARQUEE_TRAILING_REACH = .25f

/** 末端按藏起来的长度淡出：窗口刚好放得下时没有柔化，一旦放不下很快淡到底，不留硬切口。 */
internal fun softMarqueeTrailingFade(content: Int, window: Int, leading: Float, edge: Float): Float =
    if (edge <= 0f) 0f else maxOf((content - window) / (edge * MARQUEE_TRAILING_REACH), leading).coerceIn(0f, 1f)

/** 转屏途中可见窗口宽度的连续插值：仅当旧朝向确实裁剪溢出时，按新旧字宽比折算后再随转屏进度平滑展开。 */
internal fun softMarqueeTurnWindow(source: SoftMarqueeTurnSnapshot?, content: Int, window: Int, progress: Float): Float {
    if (source == null || source.content <= 0 || content <= 0 || window <= 0) return window.toFloat()
    // 旧朝向本身未溢出时不强行缩窄窗口，避免无滚动短歌名/歌手在转屏时被误裁。
    if (source.window >= source.content) return window.toFloat()
    val from = source.window.toFloat() * content / source.content
    return motionLerp(from, window.toFloat(), progress.coerceIn(0f, 1f)).coerceAtLeast(1f)
}

internal fun marqueeVisibleWidth(source: SoftMarqueeTurnSnapshot, content: Int, window: Int, progress: Float): Float =
    if (source.window >= source.content && window < content)
        motionLerp(content.toFloat(), window.toFloat(), progress.coerceIn(0f, 1f))
    else softMarqueeTurnWindow(source, content, window, progress)

/** 用同一个转屏进度衔接窗口和滚动位置，靠近下一遍开头时沿最近方向归位。 */
internal fun marqueeTurnOffset(source: SoftMarqueeTurnSnapshot, content: Int, window: Int,
    drawnWidth: Float, progress: Float): Float {
    if (source.content <= 0 || source.offset <= 0f || content <= 0) return 0f
    val start = source.offset * content / source.content
    val cycle = content + (drawnWidth / 3f).roundToInt()
    val fromEnd = source.offset > (source.content + source.window / 3f) / 2f
    val remaining = (source.content + (source.window / 3f).roundToInt() - source.offset) * content / source.content
    val anchor = if (fromEnd) (cycle - remaining).coerceAtLeast(0f) else start
    if (content > window) return anchor
    return motionLerp(anchor, if (fromEnd) cycle.toFloat() else 0f, progress.coerceIn(0f, 1f))
}

/** 滚到哪里、文字和窗口各多宽；窗口宽度变化时不从头再来。 */
@Stable
internal class SoftMarqueeState(private val keeps: Boolean, handWindow: State<Int>? = null) : LayoutModifier {
    /** 拖动开始时持有器会换新，必须可观察，否则是否放得下还按旧持有器的结果算。 */
    var handWindow by mutableStateOf(handWindow)
    var offset by mutableFloatStateOf(0f)
        private set
    var content by mutableIntStateOf(0)
        private set
    var window by mutableIntStateOf(0)
        private set
    private var pendingRestore: SoftMarqueeTurnSnapshot? = null
    /** 拖动预览里的绘制期窗口，不会比排版出来的更宽；-1 表示沿用布局测量出来的窗口。 */
    val effectiveWindow: Int get() = handWindow?.value?.takeIf { it >= 0 }?.coerceAtMost(window) ?: window
    val distance get() = content + (effectiveWindow / 3f).roundToInt()
    val overflows by derivedStateOf { val w = effectiveWindow; content > w && w > 0 }
    val layered by derivedStateOf { overflows || offset > 0f }

    /** 从转屏前快照延续滚动位置（首次测量出新字宽后按比例折算）。 */
    fun restore(snapshot: SoftMarqueeTurnSnapshot) {
        if (!keeps || content > 0) return
        pendingRestore = snapshot
    }

    fun resize(text: Int, visible: Int) {
        val restored = pendingRestore
        if (restored != null && text > 0) {
            pendingRestore = null
            offset = if (restored.content > 0) restored.offset * text / restored.content else 0f
            content = text
            window = visible
            return
        }
        if (text != content) {
            // 同一段文字只是字号变了，停在同一个字上。
            offset = if (keeps && content > 0) offset * text / content else 0f
            content = text
        }
        window = visible
    }

    /** 播放页隐藏后复位到开头，下次打开不会闪回上次关闭时的滚动位置。 */
    fun reset() {
        offset = 0f
        pendingRestore = null
    }

    fun finishTurn(source: SoftMarqueeTurnSnapshot) {
        if (content <= 0 || effectiveWindow <= 0) return
        offset = if (overflows) marqueeTurnOffset(source, content, effectiveWindow, effectiveWindow.toFloat(), 1f) else 0f
    }

    /** 往前滚；到头换下一遍时返回 true。 */
    fun advance(delta: Float): Boolean {
        offset += delta
        if (offset < distance) return false
        offset = 0f
        return true
    }

    /** 放得下了就近回到开头，不闪回。 */
    fun settle(seconds: Float) {
        val total = distance.toFloat()
        val target = if (offset > total / 2f) total else 0f
        val next = offset + (target - offset) * (seconds * MARQUEE_RETURN_RATE).coerceIn(0f, 1f)
        offset = if (abs(target - next) < .5f) 0f else next
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        val width = constraints.constrainWidth(placeable.width)
        resize(placeable.width, width)
        return layout(width, placeable.height) { placeable.place(0, 0) }
    }

    // 外层先问自然大小再决定窗口，问的时候不能改动滚动状态。
    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = measurable.maxIntrinsicWidth(height)
    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.maxIntrinsicHeight(Constraints.Infinity)
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) =
        measurable.minIntrinsicHeight(Constraints.Infinity)
}

/**
 * 放不下时滚动并柔化两端的单行文字，放得下就原样显示。
 * 系统跑马灯不给出当前滚到哪里，起点那一侧没法按位置柔化，所以节奏照它的默认值自己滚。
 * running 为 false 时停在当前位置。给出 [text] 后，换字号、换窗口宽度都接着滚，只有文字换了才从头开始；
 * 传入 [turnKey] 后，横竖屏切换期间会保留滚动偏移并按转屏进度平滑衔接可见窗口与边缘柔化。
 */
@Composable
internal fun Modifier.softMarquee(running: Boolean = true, text: String? = null, turnKey: String? = null,
    handWindow: State<Int>? = null): Modifier {
    val turn = LocalPhonePlayerTurn.current
    val playerVisible = LocalPlayerVisible.current
    val state = remember(text) {
        SoftMarqueeState(text != null, handWindow).also { instance ->
            if (text != null && turn != null && turnKey != null) {
                turn.marqueeSnapshots[turnKey]?.takeIf { it.text == text }?.let(instance::restore)
            }
        }
    }
    // 画布节点列表变化时窗口持有器会换新实例，只更新引用，保留滚动位置。
    state.handWindow = handWindow
    var turnSource by remember(text, turn, turnKey) {
        mutableStateOf(
            if (text != null && turn != null && turnKey != null && turn.isTurning && turn.orientationChanging)
                turn.marqueeSnapshots[turnKey]?.takeIf { it.text == text } else null,
        )
    }
    SideEffect {
        if (!playerVisible) {
            state.reset()
            turnSource = null
            if (turnKey != null) turn?.marqueeSnapshots?.remove(turnKey)
        }
    }
    if (turn != null && turnKey != null && text != null) {
        DisposableEffect(turn, turnKey, text, state) {
            val listener = {
                val width = state.effectiveWindow
                if (state.content > 0 && width > 0) {
                    // 连续转屏时从屏幕上这一帧接力，不能重新用第一次转屏的起点。
                    val previous = turnSource?.takeIf { turn.isTurning && turn.orientationChanging }
                    val progress = if (previous == null) 1f else turn.drawingProgress(turnKey)
                    val shown = previous?.let { marqueeVisibleWidth(it, state.content, width, progress) } ?: width.toFloat()
                    val offset = previous?.let { marqueeTurnOffset(it, state.content, width, shown, progress) } ?: state.offset
                    val snapshot = SoftMarqueeTurnSnapshot(text, offset, state.content, shown.roundToInt())
                    turn.marqueeSnapshots[turnKey] = snapshot
                    turnSource = snapshot
                }
            }
            turn.beforeLayoutChange(state, listener)
            onDispose { turn.removeLayoutChangeListener(state) }
        }
        LaunchedEffect(turn, turnKey, text) {
            snapshotFlow { turn.isTurning && turn.orientationChanging }.collect { turning ->
                if (!turning) {
                    turnSource?.let(state::finishTurn)
                    turnSource = null
                    if (turn.marqueeSnapshots[turnKey]?.text == text) turn.marqueeSnapshots.remove(turnKey)
                } else if (turnSource == null) {
                    turnSource = turn.marqueeSnapshots[turnKey]?.takeIf { it.text == text }
                }
            }
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current.density
    val active = running && playerVisible
    LaunchedEffect(state, active, density, turn) {
        if (!active) return@LaunchedEffect
        snapshotFlow {
            Triple(state.overflows, state.content.takeIf { text == null }, turn?.let { it.isTurning && it.orientationChanging } == true)
        }.collectLatest { (overflows, _, turning) ->
            // 转屏衔接期间冻结滚动偏移，避免与窗口拉伸动画互相打架；转稳后从原位置无缝继续。
            if (turning) return@collectLatest
            // 按帧推进，与系统跑马灯一样不受动画时长缩放影响；窗口途中变化也不会跳。
            var last = withFrameNanos { it }
            suspend fun frame(): Float = withFrameNanos { now -> ((now - last) / 1e9f).coerceIn(0f, .1f).also { last = now } }
            if (!overflows) {
                while (state.offset > 0f) state.settle(frame())
                return@collectLatest
            }
            while (true) {
                if (state.offset == 0f) {
                    delay(MARQUEE_DELAY_MS)
                    last = withFrameNanos { it }
                }
                while (!state.advance(MARQUEE_SPEED_DP * density * frame())) Unit
            }
        }
    }
    // 仅当旧朝向确实溢出或有滚动偏移时，转屏期才需要柔化/平滑展开窗口；短歌名/歌手不走离屏也不裁剪。
    fun turningClipNow(): Boolean {
        val src = turnSource ?: return false
        return turn != null && turnKey != null && turn.isTurning && turn.orientationChanging &&
            (src.window < src.content || src.offset > 0f || state.overflows)
    }
    val layerPaint = remember { Paint() }
    // 柔化用绘制时的临时图层，不用常驻离屏缓存：转屏准备帧里封面的圆角裁剪会漏进新建的缓存，
    // 文字不变就不重画，歌名开头会一直缺一角；临时图层每帧重画，不会留下残缺。
    // 外面的空图层只隔离滚动时的重新录制，不产生缓存。
    return graphicsLayer { }.drawWithContent {
        val turning = turningClipNow()
        val hand = handWindow?.value?.takeIf { it >= 0 }
        if (!state.layered && !turning) { drawContent(); return@drawWithContent }
        val progress = if (turning) turn!!.drawingProgress(turnKey!!) else 1f
        val drawnWidth = when {
            turning -> marqueeVisibleWidth(turnSource!!, state.content, state.effectiveWindow, progress)
            hand != null -> hand.toFloat()
            else -> size.width
        }.coerceIn(1f, if (turning) Float.MAX_VALUE else size.width.coerceAtLeast(1f))
        val drawnWindowInt = drawnWidth.roundToInt().coerceAtLeast(1)
        val scrolled = if (turning) marqueeTurnOffset(turnSource!!, state.content, state.effectiveWindow,
            drawnWidth, progress) else state.offset
        val distance = (state.content + (drawnWidth / 3f)).roundToInt().coerceAtLeast(1)
        val start = if (rtl) drawnWidth - state.content + scrolled else -scrolled
        val next = if (rtl) start - distance else start + distance
        val clipLeft = if (turning && rtl) (size.width - drawnWidth).coerceAtLeast(0f) else 0f
        val clipRight = if (turning && rtl) size.width else drawnWidth
        val edge = minOf(MARQUEE_EDGE_DP * density, drawnWidth * .2f)
        val part = (edge / drawnWidth.coerceAtLeast(1f)).coerceIn(0f, .5f)
        val fade = softMarqueeLeadingFade(scrolled, distance.toFloat(), edge)
        val trailing = softMarqueeTrailingFade(state.content, drawnWindowInt, fade, edge)
        // 只裁水平窗口，纵向留余量，防止缩放或自定义字体上下外伸笔画被切平。
        clipRect(clipLeft, -size.height, clipRight, size.height * 2f) {
            val canvas = drawContext.canvas
            canvas.saveLayer(Rect(clipLeft, -size.height, clipRight, size.height * 2f), layerPaint)
            translate(left = start) { this@drawWithContent.drawContent() }
            if (scrolled > 0f) translate(left = next) { this@drawWithContent.drawContent() }
            if (fade > 0f || trailing > 0f) {
                val leadingColor = Color.Black.copy(alpha = 1f - fade)
                val trailingColor = Color.Black.copy(alpha = 1f - trailing)
                val startX = clipLeft
                val endX = clipRight
                val leftColor = if (rtl) trailingColor else leadingColor
                val rightColor = if (rtl) leadingColor else trailingColor
                drawRect(
                    Brush.horizontalGradient(
                        0f to leftColor, part to Color.Black, 1f - part to Color.Black, 1f to rightColor,
                        startX = startX, endX = endX,
                    ),
                    topLeft = androidx.compose.ui.geometry.Offset(startX, -size.height),
                    size = androidx.compose.ui.geometry.Size((endX - startX).coerceAtLeast(0f), size.height * 3f),
                    blendMode = BlendMode.DstIn,
                )
            }
            canvas.restore()
        }
    }.then(state).graphicsLayer { }
}

/** 不滚动的单行文字在拖动期按绘制窗口裁切，不在测量阶段改约束。 */
internal fun Modifier.mscsHandWindowClip(window: State<Int>?): Modifier = if (window == null) this else graphicsLayer {
    val w = window.value
    val clipped = w >= 0 && w < size.width - .5f
    clip = clipped
    if (clipped) shape = MscsWindowShape(androidx.compose.ui.geometry.Rect(0f, 0f, w.toFloat(), size.height))
}

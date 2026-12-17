package com.musicone.playerstyle

import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.musicone.PhonePlayerTurn
import com.musicone.motionLerp
import kotlin.math.roundToInt

/** 列表里正在唱的那句固定停在这个比例处；作者写的停靠位置由外面的窗口实现。 */
internal const val MSCS_LYRIC_FOCUS = .36f
/** 唱完的句子要在窗口外走完，列表上方至少多留这么多。 */
private const val LYRIC_ABOVE_DP = 112f
private const val LYRIC_BELOW_DP = 24f

/** 歌词在某个状态里的高度与当前句停靠位置。 */
internal data class MscsExtent(val heightDp: Float?, val heightFraction: Float?, val focus: Float)

/** 歌词列表的实际排版尺寸，由画布在测量前写好。 */
@Stable
internal class MscsLyricExtent {
    var width by mutableIntStateOf(0)
    var height by mutableIntStateOf(0)
}

/** 窗口高 [window]、当前句停在 [focus] 处时，列表至少要排多高才不会露出自己的边。 */
internal fun mscsLyricListHeight(window: Float, focus: Float, density: Float): Float = maxOf(
    (window * focus + LYRIC_ABOVE_DP * density) / MSCS_LYRIC_FOCUS,
    (window * (1f - focus) + LYRIC_BELOW_DP * density) / (1f - MSCS_LYRIC_FOCUS))

internal fun mscsLyricListHeight(extents: List<MscsExtent>, reference: Float, page: Int, density: Float): Int =
    extents.maxOfOrNull {
        val window = mscsTargetDimensionPx(it.heightDp, it.heightFraction, reference, page, density)?.toFloat() ?: page.toFloat()
        mscsLyricListHeight(window, it.focus, density)
    }?.roundToInt() ?: 0

/** 没写渐隐时上下各留一小段，唱完的句子滑出去而不是整行消失。 */
private const val LYRIC_EDGE_DP = 20f

/** 窗口相对正在唱的那句的位置，以及四边渐隐的长度，单位像素。 */
internal data class MscsLyricFrame(val left: Float, val top: Float, val right: Float, val bottom: Float,
    val fadeLeft: Float, val fadeTop: Float, val fadeRight: Float, val fadeBottom: Float) {
    fun mix(to: MscsLyricFrame, p: Float) = MscsLyricFrame(motionLerp(left, to.left, p), motionLerp(top, to.top, p),
        motionLerp(right, to.right, p), motionLerp(bottom, to.bottom, p), motionLerp(fadeLeft, to.fadeLeft, p),
        motionLerp(fadeTop, to.fadeTop, p), motionLerp(fadeRight, to.fadeRight, p), motionLerp(fadeBottom, to.fadeBottom, p))
}

internal fun mscsLyricFrame(size: Size, pivot: Offset, fade: MscsFade?, density: Float): MscsLyricFrame {
    val edge = minOf(LYRIC_EDGE_DP * density, size.height * .25f)
    return MscsLyricFrame(-pivot.x, -pivot.y, size.width - pivot.x, size.height - pivot.y,
        (fade?.left ?: 0f) * size.width, if (fade == null) edge else fade.top * size.height,
        (fade?.right ?: 0f) * size.width, if (fade == null) edge else fade.bottom * size.height)
}

/** 转屏时窗口从此刻的大小连续变到新布局的大小；中途反向时从眼前的大小接着变。 */
internal class MscsLyricWindowTurn {
    private var last: MscsLyricFrame? = null
    private var source: MscsLyricFrame? = null

    fun capture() { source = last }

    /** 只看此刻窗口在哪，不改动记录；触摸范围据此裁切。 */
    fun peek(target: MscsLyricFrame, turning: Boolean, progress: Float): MscsLyricFrame =
        if (!turning) target else source?.mix(target, progress.coerceIn(0f, 1f)) ?: target

    fun frame(target: MscsLyricFrame, turning: Boolean, progress: Float): MscsLyricFrame {
        if (!turning) source = null
        return (source?.mix(target, progress.coerceIn(0f, 1f)) ?: target).also { last = it }
    }
}

/**
 * 歌词隔着一扇窗看：列表按各状态里最大的尺寸排好后不再变，开合只改变窗口的大小和位置，
 * 当前句始终停在窗口约定的地方。渐隐和裁剪都在窗口边缘，句子是滑出去的，不会整行消失。
 * 窗口在转屏的图层里面，跟着歌词一起转，同时由旧大小变到新大小。
 */
@Composable
internal fun MscsLyricViewport(extent: MscsLyricExtent, focus: () -> Float, side: Float, turn: PhonePlayerTurn?, key: String,
    fade: MscsFade?, presence: () -> Float, modifier: Modifier, content: @Composable (Modifier) -> Unit) {
    val window = remember(turn) { MscsLyricWindowTurn() }
    if (turn != null) DisposableEffect(turn, window) {
        turn.beforeLayoutChange(window, window::capture)
        onDispose { turn.removeLayoutChangeListener(window) }
    }
    fun turning() = turn != null && turn.isTurning && turn.orientationChanging
    Box(modifier.fillMaxSize().graphicsLayer {
        // 离屏图层会按自己的框裁掉内容；转屏时窗口可能比新布局大，改为在画布上单独开一块。
        val moving = turning()
        compositingStrategy = if (moving) CompositingStrategy.Auto else CompositingStrategy.Offscreen
        // 列表比窗口高，只在绘制时裁的话，看不见的部分仍会盖住封面和按钮抢走点按。
        shape = if (!moving) RectangleShape else {
            val pivot = Offset(size.width * side, size.height * focus())
            val shown = window.peek(mscsLyricFrame(size, pivot, fade, density), true, turn!!.drawingProgress(key))
            MscsWindowShape(Rect(pivot.x + shown.left, pivot.y + shown.top, pivot.x + shown.right, pivot.y + shown.bottom))
        }
        clip = true
    }.drawWithContent {
        val pivot = Offset(size.width * side, size.height * focus())
        val moving = turning()
        val shown = window.frame(mscsLyricFrame(size, pivot, fade, density), moving, if (moving) turn!!.drawingProgress(key) else 1f)
        val area = Rect(pivot.x + shown.left, pivot.y + shown.top, pivot.x + shown.right, pivot.y + shown.bottom)
        if (area.width <= 0f || area.height <= 0f) return@drawWithContent
        // 飞向播放条途中只有作者写明的渐隐会逐渐收掉，默认的上下边一直保留。
        val edge = if (fade == null) Color.Transparent else Color.Black.copy(alpha = 1f - presence().coerceIn(0f, 1f))
        fun paint() {
            clipRect(area.left, area.top, area.right, area.bottom) { this@drawWithContent.drawContent() }
            drawLyricFade(area, shown, edge)
        }
        if (!moving) paint() else drawIntoCanvas { canvas ->
            canvas.saveLayer(area, Paint())
            paint()
            canvas.restore()
        }
    }.layout { measurable, constraints ->
        val height = constraints.maxHeight
        val width = extent.width.takeIf { it > 0 } ?: constraints.maxWidth
        val list = maxOf(extent.height, height)
        val placeable = measurable.measure(Constraints.fixed(width, list))
        layout(constraints.maxWidth, height) {
            placeable.placeWithLayer(((constraints.maxWidth - width) * side).roundToInt(), 0) {
                translationY = height * focus() - list * MSCS_LYRIC_FOCUS
            }
        }
    }, propagateMinConstraints = true) { content(Modifier.fillMaxSize()) }
}

private fun DrawScope.drawLyricFade(area: Rect, frame: MscsLyricFrame, edge: Color) {
    fun band(brush: Brush) = drawRect(brush, area.topLeft, area.size, blendMode = BlendMode.DstIn)
    if (frame.fadeLeft > .5f) band(Brush.horizontalGradient(listOf(edge, Color.Black), area.left, area.left + frame.fadeLeft))
    if (frame.fadeRight > .5f) band(Brush.horizontalGradient(listOf(Color.Black, edge), area.right - frame.fadeRight, area.right))
    if (frame.fadeTop > .5f) band(Brush.verticalGradient(listOf(edge, Color.Black), area.top, area.top + frame.fadeTop))
    if (frame.fadeBottom > .5f) band(Brush.verticalGradient(listOf(Color.Black, edge), area.bottom - frame.fadeBottom, area.bottom))
}

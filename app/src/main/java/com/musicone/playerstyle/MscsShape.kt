package com.musicone.playerstyle

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.musicone.HighRefreshRateWhile
import com.musicone.playerProgressClamp
import com.musicone.playerProgressFraction
import com.musicone.playerProgressOverscrollAnchorY
import com.musicone.sourceintegration.HostIconSlot
import com.musicone.sourceintegration.LocalHostElementStyle
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

private fun MscsGradient.entries(): Array<Pair<Float, Color>> = colors.mapIndexed { index, color ->
    (stops?.get(index) ?: (index.toFloat() / colors.lastIndex.coerceAtLeast(1))) to color }.toTypedArray()

/** 线性渐变的方向与长度同 CSS：整个框恰好从首色走到末色。 */
internal fun MscsGradient.brush(size: Size): Brush {
    val center = Offset(size.width / 2f, size.height / 2f)
    return when (kind) {
        MscsGradientKind.LINEAR -> {
            val radians = angle * Math.PI / 180.0
            val x = sin(radians).toFloat()
            val y = -cos(radians).toFloat()
            val half = (abs(size.width * x) + abs(size.height * y)) / 2f
            Brush.linearGradient(*entries(), start = center - Offset(x * half, y * half), end = center + Offset(x * half, y * half))
        }
        MscsGradientKind.RADIAL -> Brush.radialGradient(*entries(), center = center, radius = (max(size.width, size.height) / 2f).coerceAtLeast(1f))
        MscsGradientKind.SWEEP -> Brush.sweepGradient(*entries(), center = center)
    }
}

/** 扫描渐变从 angle 指向的方向开始；画布默认从三点钟开始，所以整体转过去再画。 */
internal fun DrawScope.drawMscsGradient(gradient: MscsGradient) {
    val brush = gradient.brush(size)
    if (gradient.kind != MscsGradientKind.SWEEP) drawRect(brush)
    else rotate(gradient.angle - 90f) { drawCircle(brush, radius = hypot(size.width, size.height) / 2f + 1f) }
}

@Composable
internal fun MscsShape(extras: MscsElementExtras, modifier: Modifier) {
    val style = LocalHostElementStyle.current
    val color = style.background ?: style.color ?: LocalContentColor.current
    val outline = mscsOutline("shape", extras, style)
    val gradient = extras.gradient
    Canvas(modifier.fillMaxSize()) {
        if (extras.shape == MscsShapeKind.RING) {
            val ring = extras.ring ?: MscsRingSpec(0f, 360f)
            drawRing(ring, 1f, (style.thickness ?: 4f).dp.toPx(), gradient?.brush(size) ?: SolidColor(color))
            return@Canvas
        }
        val path = Path().apply { addOutline(outline.createOutline(size, layoutDirection, this@Canvas)) }
        if (gradient == null) drawPath(path, color) else clipPath(path) { drawMscsGradient(gradient) }
    }
}

/** 角度从正上方顺时针算起。 */
internal fun DrawScope.drawRing(ring: MscsRingSpec, fraction: Float, thickness: Float, brush: Brush) {
    val sweep = ring.sweepAngle * fraction
    if (sweep <= 0f) return
    val diameter = size.minDimension - thickness
    if (diameter <= 0f) return
    drawArc(brush, ring.startAngle - 90f, sweep, useCenter = false,
        topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f), size = Size(diameter, diameter),
        style = Stroke(thickness, cap = if (sweep >= 360f) StrokeCap.Butt else StrokeCap.Round))
}

/** 手指位置对应的进度；落在缺口里时取较近的一端。 */
internal fun mscsRingFraction(point: Offset, size: Size, ring: MscsRingSpec): Float =
    mscsRingRawFraction(point, size, ring).coerceIn(0f, 1f)

/** 圆环原始比例：落在缺口里时朝较近端点继续延伸，供越界拉动取弹性量。 */
internal fun mscsRingRawFraction(point: Offset, size: Size, ring: MscsRingSpec): Float {
    if (ring.sweepAngle <= 0f) return 0f
    val angle = atan2(point.x - size.width / 2f, size.height / 2f - point.y) * 180f / Math.PI.toFloat()
    val from = (((angle - ring.startAngle) % 360f) + 360f) % 360f
    if (ring.sweepAngle >= 360f) return from / 360f
    if (from <= ring.sweepAngle) return from / ring.sweepAngle
    val gap = 360f - ring.sweepAngle
    val pastEnd = from - ring.sweepAngle
    return if (pastEnd <= gap - pastEnd) 1f + pastEnd / ring.sweepAngle else -((gap - pastEnd) / ring.sweepAngle)
}

/** 环带接触摸，主要向外留余量；环中间和四个角的点击留给下面的封面。 */
internal class MscsRingTouchShape(private val density: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f
        val inner = radius - minOf(RING_TOUCH_INSIDE_DP * this.density, radius * .3f)
        val outer = radius + RING_TOUCH_OUTSIDE_DP * this.density
        return Outline.Generic(Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(Rect(center - Offset(outer, outer), Size(outer * 2f, outer * 2f)))
            addOval(Rect(center - Offset(inner, inner), Size(inner * 2f, inner * 2f)))
        })
    }
}

private const val RING_TOUCH_INSIDE_DP = 20f
private const val RING_TOUCH_OUTSIDE_DP = 28f

/** 绕成一圈的进度条：点击平滑滑到目标，拖动时先预览，松手才真正跳转。 */
@Composable
internal fun MscsRingProgress(ring: MscsRingSpec, env: MscsEnvironment, modifier: Modifier) {
    val style = LocalHostElementStyle.current
    val latestStyle = rememberUpdatedState(style)
    val latestEnv = rememberUpdatedState(env)
    val ink = LocalContentColor.current
    val played = style.color ?: ink.copy(alpha = .72f)
    val rail = style.trackColor ?: ink.copy(alpha = .23f)
    val timeline = env.signals.timeline.value
    val seek = rememberMscsProgressSeek(env)
    HighRefreshRateWhile(seek.dragging)
    val fraction = { seek.fraction() }
    Box(modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(timeline.durationMs.let { if (it > 0) timeline.positionMs.toFloat() / it else 0f }, 0f..1f)
        setProgress { value ->
            val now = latestEnv.value.context.timeline
            val origin = playerProgressFraction(now.positionMs, now.durationMs)
            seek.tap(value, origin, now.trackId, now.generation, now.durationMs) {
                mscsCommitProgress(latestEnv.value, now.trackId, value)
            }
            true
        }
    }) {
        val stretch = if (style.overscroll != null) Modifier.graphicsLayer {
            val scale = seek.overscroll.scale
            scaleX = scale
            scaleY = scale
        } else Modifier
        Box(Modifier.fillMaxSize().then(stretch)) {
            Canvas(Modifier.fillMaxSize()) {
                val thickness = (style.liveThickness?.value ?: (style.thickness ?: 5f)).dp.toPx()
                drawRing(ring, 1f, thickness, SolidColor(style.liveTrackColor?.value ?: rail))
                drawRing(ring, fraction(), thickness, SolidColor(style.liveColor?.value ?: played))
            }
            style.icons?.let { icons -> icons.of(HostIconSlot.THUMB)?.let { thumb ->
                Box(Modifier.fillMaxSize().graphicsLayer { rotationZ = ring.startAngle + ring.sweepAngle * fraction() },
                    contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.size(icons.thumbSize).graphicsLayer {
                        val thickness = (style.liveThickness?.value ?: (style.thickness ?: 5f)).dp.toPx()
                        translationY = (thickness - size.height) / 2f
                        val target = icons.thumbSize.value.coerceAtLeast(.01f)
                        val ratio = (style.liveThumbSize?.value ?: target) / target
                        scaleX = ratio
                        scaleY = ratio
                    }) { thumb(Modifier.fillMaxSize()) }
                }
            } }
        }
        if (ring.touch) Box(Modifier.fillMaxSize().pointerInput(ring, style.overscroll) {
            mscsProgressGesture(
                latest = latestEnv,
                seek = seek,
                overscroll = { latestStyle.value.overscroll },
                rawFraction = { point, bounds -> mscsRingRawFraction(point, bounds, ring) },
                adjust = { previous, next ->
                    // 跨过起点时停在端点，不从结尾直接跳回开头。
                    if (abs(playerProgressClamp(next) - playerProgressClamp(previous)) > .5f)
                        (if (playerProgressClamp(previous) > .5f) 1f else 0f) else next
                },
            )
        })
    }
}

/** 根据纵向触点计算竖向进度条的原始比例；超出上下边界时继续线性延伸，供越界拉动取弹性量。 */
internal fun mscsVerticalRawFraction(y: Float, height: Float, inverted: Boolean): Float {
    if (height <= 0f) return 0f
    val raw = y / height
    return if (inverted) raw else 1f - raw
}

/** 根据纵向触点计算竖向进度条的比例；默认底部为 0、顶部为 1，inverted 时顶部为 0、底部为 1。 */
internal fun mscsVerticalProgressFraction(y: Float, height: Float, inverted: Boolean): Float =
    mscsVerticalRawFraction(y, height, inverted).coerceIn(0f, 1f)

/** 竖向进度条：点击平滑滑到目标，上下拖动预览，松手才真正跳转；适配东方书脊、黑胶音轨等非传统构图。 */
@Composable
internal fun MscsVerticalProgress(spec: MscsVerticalProgressSpec, env: MscsEnvironment, modifier: Modifier) {
    val style = LocalHostElementStyle.current
    val latestStyle = rememberUpdatedState(style)
    val latestEnv = rememberUpdatedState(env)
    val ink = LocalContentColor.current
    val played = style.color ?: ink.copy(alpha = .78f)
    val rail = style.trackColor ?: ink.copy(alpha = .22f)
    val timeline = env.signals.timeline.value
    val seek = rememberMscsProgressSeek(env)
    HighRefreshRateWhile(seek.dragging)
    val fraction = { seek.fraction() }
    Box(modifier.semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(timeline.durationMs.let { if (it > 0) timeline.positionMs.toFloat() / it else 0f }, 0f..1f)
        setProgress { value ->
            val now = latestEnv.value.context.timeline
            val origin = playerProgressFraction(now.positionMs, now.durationMs)
            seek.tap(value, origin, now.trackId, now.generation, now.durationMs) {
                mscsCommitProgress(latestEnv.value, now.trackId, value)
            }
            true
        }
    }) {
        val stretch = if (style.overscroll != null) Modifier.graphicsLayer {
            transformOrigin = TransformOrigin(.5f, playerProgressOverscrollAnchorY(seek.overscroll.direction, spec.inverted))
            scaleY = seek.overscroll.scale
        } else Modifier
        Box(Modifier.fillMaxSize().then(stretch)) {
            Canvas(Modifier.fillMaxSize()) {
                val thickness = (style.liveThickness?.value ?: (style.thickness ?: 3f)).dp.toPx().coerceAtMost(size.width.coerceAtLeast(1f))
                val cx = size.width / 2f
                val pad = thickness / 2f
                val topY = pad
                val bottomY = (size.height - pad).coerceAtLeast(topY)
                drawLine(style.liveTrackColor?.value ?: rail, Offset(cx, topY), Offset(cx, bottomY), thickness, StrokeCap.Round)
                val p = fraction()
                val span = bottomY - topY
                if (p > 0f && span > 0f) {
                    if (spec.inverted) {
                        drawLine(style.liveColor?.value ?: played, Offset(cx, topY), Offset(cx, topY + span * p), thickness, StrokeCap.Round)
                    } else {
                        drawLine(style.liveColor?.value ?: played, Offset(cx, bottomY), Offset(cx, bottomY - span * p), thickness, StrokeCap.Round)
                    }
                }
            }
            style.icons?.let { icons -> icons.of(HostIconSlot.THUMB)?.let { thumb ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val trackHeight = constraints.maxHeight.toFloat()
                    Box(Modifier.align(Alignment.TopCenter).size(icons.thumbSize).graphicsLayer {
                        val thickness = (style.liveThickness?.value ?: (style.thickness ?: 3f)).dp.toPx()
                        val pad = thickness / 2f
                        val span = (trackHeight - thickness).coerceAtLeast(0f)
                        val p = fraction()
                        val y = if (spec.inverted) pad + span * p else pad + span * (1f - p)
                        translationY = y - size.height / 2f
                        val target = icons.thumbSize.value.coerceAtLeast(.01f)
                        val ratio = (style.liveThumbSize?.value ?: target) / target
                        scaleX = ratio
                        scaleY = ratio
                    }) { thumb(Modifier.fillMaxSize()) }
                }
            } }
        }
        if (spec.touch) Box(Modifier.fillMaxSize().pointerInput(spec, style.overscroll) {
            mscsProgressGesture(
                latest = latestEnv,
                seek = seek,
                overscroll = { latestStyle.value.overscroll },
                rawFraction = { point, bounds -> mscsVerticalRawFraction(point.y, bounds.height, spec.inverted) },
                onSeeking = { latestEnv.value.runtime.seeking = it },
            )
        })
    }
}

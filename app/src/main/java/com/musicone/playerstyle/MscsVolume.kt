package com.musicone.playerstyle

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.musicone.ExperiencePreferences
import com.musicone.HighRefreshRateWhile
import com.musicone.MediaVolumeController
import com.musicone.MediaVolumeLevel
import com.musicone.VolumeStepGate
import com.musicone.musicMotion
import com.musicone.playerProgressClamp
import com.musicone.PlayerOverscrollState
import com.musicone.PlayerOverscrollStyle
import com.musicone.playerProgressOverscrollAnchorX
import com.musicone.playerProgressOverscrollAnchorY
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.HostIconSlot
import com.musicone.sourceintegration.LocalHostElementStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val VOLUME_SYNC_MS = 220
private const val VOLUME_SETTLE_MS = 280
private const val VOLUME_TAP_MS = 240

/**
 * 音量条的状态：手指拖动时画面连续跟手，只在跨档时静默写系统音量；
 * 外部变化在拖动期间不抢滑块，松手后平滑落到实际生效的档位。
 */
@Stable
internal class MscsVolumeState(
    private val controller: MediaVolumeController,
    private val scope: CoroutineScope,
    initial: Float,
) {
    private val display = Animatable(initial.coerceIn(0f, 1f))
    var dragged by mutableStateOf<Float?>(null)
        private set
    var pressed by mutableStateOf(false)
        private set
    /** 无障碍读取的档位值：只在跨档或外部同步时更新，避免拖动每一帧触发重组。 */
    private var semanticFraction by mutableFloatStateOf(initial.coerceIn(0f, 1f))
    val overscroll = PlayerOverscrollState(scope)
    private var animationJob: Job? = null
    private val gate = VolumeStepGate()
    private var activeLevel: MediaVolumeLevel? = null
    private var lastApplied = 0

    val active: Boolean get() = pressed

    val semanticValue: Float get() = semanticFraction

    fun fraction(): Float = playerProgressClamp(dragged ?: display.value)


    fun press() {
        if (pressed) return
        pressed = true
        animationJob?.cancel()
        animationJob = null
        val level = controller.level()
        activeLevel = level
        lastApplied = level.value
        semanticFraction = level.fraction
        gate.start(level)
        controller.beginPress()
    }

    fun dragTo(value: Float, rawOverscroll: Float, style: PlayerOverscrollStyle?) {
        if (!pressed) return
        dragged = playerProgressClamp(value)
        overscroll.pull(rawOverscroll, style)
        writeAt(value)
    }

    fun endDrag(value: Float) {
        if (!pressed) return
        val finalValue = dragged ?: value
        writeAt(finalValue)
        // 拖动期间外部改过音量时，松手这一下把最终目标补写回系统，滑块落到自己选定的档位。
        val actualNow = controller.level()
        if (actualNow.value != lastApplied) {
            val level = activeLevel ?: actualNow
            if (controller.writeStep(level.stepFor(playerProgressClamp(finalValue)))) {
                activeLevel = controller.level()
                lastApplied = activeLevel!!.value
            } else {
                lastApplied = controller.level().value
            }
        }
        val start = fraction()
        dragged = null
        releasePress()
        val actual = controller.level().fraction
        semanticFraction = actual
        overscroll.release()
        settle(start, actual, VOLUME_SETTLE_MS)
    }

    fun tap(value: Float) {
        if (!pressed) return
        writeAt(value)
        releasePress()
        val actual = controller.level().fraction
        semanticFraction = actual
        settle(display.value, actual, VOLUME_TAP_MS)
    }

    fun cancel() {
        if (!pressed && dragged == null) return
        val start = fraction()
        if (pressed) releasePress()
        dragged = null
        val actual = controller.level().fraction
        semanticFraction = actual
        overscroll.release()
        settle(start, actual, VOLUME_SYNC_MS)
    }

    /** 无障碍 setProgress 动作：直接落到目标档位，不产生按压状态。 */
    fun setByAccessibility(value: Float) {
        val level = controller.level()
        activeLevel = level
        gate.start(level)
        writeAt(playerProgressClamp(value))
        activeLevel = null
        gate.reset()
        val actual = controller.level().fraction
        semanticFraction = actual
        settle(display.value, actual, VOLUME_TAP_MS)
    }

    /** 外部回报：拖动期间忽略，停稳后平滑跟到新档位。 */
    fun observe(fraction: Float) {
        if (pressed || dragged != null) return
        val goal = playerProgressClamp(fraction)
        semanticFraction = goal
        if (abs(goal - display.value) < .0005f) return
        // 自己写入后的系统回报与正在走的目标相同，不重启动画，免得滑块顿一下。
        if (display.isRunning && abs(goal - display.targetValue) < .0005f) return
        animationJob?.cancel()
        animationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (ExperiencePreferences.options.reduceMotion) {
                display.snapTo(goal)
                return@launch
            }
            display.animateTo(goal, musicMotion(VOLUME_SYNC_MS))
        }
    }

    private fun writeAt(value: Float) {
        val level = activeLevel ?: controller.level().also { activeLevel = it }
        val target = gate.next(playerProgressClamp(value), level) ?: return
        if (!controller.writeStep(target)) {
            lastApplied = controller.level().value
            return
        }
        val next = controller.level()
        activeLevel = next
        lastApplied = next.value
        semanticFraction = next.fraction
        // 退回 USB 本地档位时档位区间可能改变，下一档按新范围重新对齐。
        if (next.min != level.min || next.max != level.max) gate.start(next)
    }

    private fun releasePress() {
        pressed = false
        activeLevel = null
        gate.reset()
        controller.endPress()
    }

    private fun settle(from: Float, to: Float, durationMs: Int) {
        animationJob?.cancel()
        animationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            display.snapTo(playerProgressClamp(from))
            val goal = playerProgressClamp(to)
            if (abs(goal - from) < .0005f || ExperiencePreferences.options.reduceMotion) {
                display.snapTo(goal)
                return@launch
            }
            display.animateTo(goal, musicMotion(durationMs))
        }
    }

    fun dispose() {
        animationJob?.cancel()
        overscroll.dispose()
        if (pressed) releasePress()
    }
}

@Composable
private fun rememberMscsVolumeState(env: MscsEnvironment): MscsVolumeState {
    val controller = env.playback.mediaVolume
    val scope = rememberCoroutineScope()
    val state = remember(controller, scope) {
        MscsVolumeState(controller, scope, controller.level().fraction)
    }
    val visible by remember(env) { derivedStateOf { env.visible } }
    val listener: () -> Unit = remember(state, controller) { { state.observe(controller.level().fraction) } }
    DisposableEffect(controller, state, visible) {
        if (visible) controller.addObserver(listener)
        onDispose { controller.removeObserver(listener) }
    }
    LaunchedEffect(state, visible) {
        if (visible) state.observe(controller.level().fraction)
    }
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}

/** 音量条：样式复用进度条的轨道、滑块、圆环／竖向与越界弹性，拖动直接调媒体音量。 */
@Composable
internal fun MscsVolume(extras: MscsElementExtras, env: MscsEnvironment, modifier: Modifier) {
    val style = LocalHostElementStyle.current
    val latestStyle = rememberUpdatedState(style)
    val latestEnv = rememberUpdatedState(env)
    val ink = LocalContentColor.current
    val state = rememberMscsVolumeState(env)
    HighRefreshRateWhile(state.active)
    val ring = extras.ring
    val vertical = extras.verticalProgress
    val touch = extras.touch
    val gesture = if (!touch) Modifier else Modifier.pointerInput(ring, vertical, env) {
        val raw: (Offset, Size) -> Float = when {
            ring != null -> { point, bounds -> mscsRingRawFraction(point, bounds, ring) }
            vertical != null -> { point, bounds -> mscsVerticalRawFraction(point.y, bounds.height, vertical.inverted) }
            else -> { point, bounds -> if (bounds.width <= 0f) 0f else point.x / bounds.width }
        }
        val adjust: (Float, Float) -> Float = if (ring == null) {
            { _, next -> next }
        } else {
            { previous, next ->
                if (abs(playerProgressClamp(next) - playerProgressClamp(previous)) > .5f) {
                    if (playerProgressClamp(previous) > .5f) 1f else 0f
                } else next
            }
        }
        mscsSliderGesture(
            canStart = { latestEnv.value.context.transition.interactive },
            overscroll = { latestStyle.value.overscroll },
            rawFraction = raw,
            adjust = adjust,
            onDown = { state.press() },
            onBeginDrag = { value, over, elastic -> state.dragTo(value, over, elastic) },
            onDrag = { value, over, elastic -> state.dragTo(value, over, elastic) },
            onEndDrag = { value -> state.endDrag(value) },
            onTap = { value -> state.tap(value) },
            onCancel = { state.cancel() },
        )
    }
    val accessible = modifier.semantics {
        contentDescription = "音量"
        stateDescription = "${(state.semanticValue * 100).roundToInt()}%"
        progressBarRangeInfo = ProgressBarRangeInfo(state.semanticValue, 0f..1f)
        setProgress { value ->
            state.setByAccessibility(value)
            true
        }
    }.then(gesture)
    Box(accessible) {
        when {
            ring != null -> MscsVolumeRing(state, style, ring, ink)
            vertical != null -> MscsVolumeVertical(state, style, vertical, ink)
            else -> MscsVolumeLine(state, style, ink)
        }
    }
}

@Composable
private fun MscsVolumeLine(state: MscsVolumeState, style: HostElementStyle, ink: Color) {
    val liveThickness = style.liveThickness
    val liveThumb = style.liveThumbSize
    val played = style.color ?: ink.copy(alpha = .72f)
    val rail = style.trackColor ?: ink.copy(alpha = .23f)
    val stretch = if (style.overscroll != null) Modifier.graphicsLayer {
        transformOrigin = TransformOrigin(playerProgressOverscrollAnchorX(state.overscroll.direction), .5f)
        scaleX = state.overscroll.scale
    } else Modifier
    Box(Modifier.fillMaxSize().then(stretch)) {
        Canvas(Modifier.fillMaxSize()) {
            val thickness = (liveThickness?.value ?: (style.thickness ?: 5f)).dp.toPx()
                .coerceAtMost(size.height.coerceAtLeast(1f))
            val y = size.height / 2f
            drawLine(style.liveTrackColor?.value ?: rail, Offset(0f, y), Offset(size.width, y), thickness, StrokeCap.Round)
            drawLine(style.liveColor?.value ?: played, Offset(0f, y), Offset(size.width * state.fraction(), y), thickness, StrokeCap.Round)
        }
        style.icons?.let { icons ->
            icons.of(HostIconSlot.THUMB)?.let { thumb ->
                Box(Modifier.fillMaxSize().graphicsLayer {
                    translationX = size.width * state.fraction() - icons.thumbSize.toPx() / 2f
                }, contentAlignment = Alignment.CenterStart) {
                    Box(Modifier.size(icons.thumbSize).graphicsLayer {
                        val target = icons.thumbSize.value.coerceAtLeast(.01f)
                        val ratio = (liveThumb?.value ?: target) / target
                        scaleX = ratio
                        scaleY = ratio
                    }) { thumb(Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

@Composable
private fun MscsVolumeVertical(state: MscsVolumeState, style: HostElementStyle, vertical: MscsVerticalProgressSpec, ink: Color) {
    val liveThickness = style.liveThickness
    val liveThumb = style.liveThumbSize
    val played = style.color ?: ink.copy(alpha = .78f)
    val rail = style.trackColor ?: ink.copy(alpha = .22f)
    val stretch = if (style.overscroll != null) Modifier.graphicsLayer {
        transformOrigin = TransformOrigin(.5f, playerProgressOverscrollAnchorY(state.overscroll.direction, vertical.inverted))
        scaleY = state.overscroll.scale
    } else Modifier
    Box(Modifier.fillMaxSize().then(stretch)) {
        Canvas(Modifier.fillMaxSize()) {
            val thickness = (liveThickness?.value ?: (style.thickness ?: 3f)).dp.toPx()
                .coerceAtMost(size.width.coerceAtLeast(1f))
            val cx = size.width / 2f
            val pad = thickness / 2f
            val topY = pad
            val bottomY = (size.height - pad).coerceAtLeast(topY)
            drawLine(style.liveTrackColor?.value ?: rail, Offset(cx, topY), Offset(cx, bottomY), thickness, StrokeCap.Round)
            val p = state.fraction()
            val span = bottomY - topY
            if (p > 0f && span > 0f) {
                if (vertical.inverted) {
                    drawLine(style.liveColor?.value ?: played, Offset(cx, topY), Offset(cx, topY + span * p), thickness, StrokeCap.Round)
                } else {
                    drawLine(style.liveColor?.value ?: played, Offset(cx, bottomY), Offset(cx, bottomY - span * p), thickness, StrokeCap.Round)
                }
            }
        }
        style.icons?.let { icons ->
            icons.of(HostIconSlot.THUMB)?.let { thumb ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val trackHeight = constraints.maxHeight.toFloat()
                    Box(Modifier.align(Alignment.TopCenter).size(icons.thumbSize).graphicsLayer {
                        val thickness = (liveThickness?.value ?: (style.thickness ?: 3f)).dp.toPx()
                        val pad = thickness / 2f
                        val span = (trackHeight - thickness).coerceAtLeast(0f)
                        val p = state.fraction()
                        val y = if (vertical.inverted) pad + span * p else pad + span * (1f - p)
                        translationY = y - size.height / 2f
                        val target = icons.thumbSize.value.coerceAtLeast(.01f)
                        val ratio = (liveThumb?.value ?: target) / target
                        scaleX = ratio
                        scaleY = ratio
                    }) { thumb(Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

@Composable
private fun MscsVolumeRing(state: MscsVolumeState, style: HostElementStyle, ring: MscsRingSpec, ink: Color) {
    val liveThickness = style.liveThickness
    val liveThumb = style.liveThumbSize
    val played = style.color ?: ink.copy(alpha = .72f)
    val rail = style.trackColor ?: ink.copy(alpha = .23f)
    val stretch = if (style.overscroll != null) Modifier.graphicsLayer {
        val scale = state.overscroll.scale
        scaleX = scale
        scaleY = scale
    } else Modifier
    Box(Modifier.fillMaxSize().then(stretch)) {
        Canvas(Modifier.fillMaxSize()) {
            val thickness = (liveThickness?.value ?: (style.thickness ?: 5f)).dp.toPx()
            drawRing(ring, 1f, thickness, SolidColor(style.liveTrackColor?.value ?: rail))
            drawRing(ring, state.fraction(), thickness, SolidColor(style.liveColor?.value ?: played))
        }
        style.icons?.let { icons ->
            icons.of(HostIconSlot.THUMB)?.let { thumb ->
                Box(Modifier.fillMaxSize().graphicsLayer {
                    rotationZ = ring.startAngle + ring.sweepAngle * state.fraction()
                }, contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.size(icons.thumbSize).graphicsLayer {
                        val thickness = (liveThickness?.value ?: (style.thickness ?: 5f)).dp.toPx()
                        translationY = (thickness - size.height) / 2f
                        val target = icons.thumbSize.value.coerceAtLeast(.01f)
                        val ratio = (liveThumb?.value ?: target) / target
                        scaleX = ratio
                        scaleY = ratio
                    }) { thumb(Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

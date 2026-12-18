package com.musicone.playerstyle

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.musicone.ExperiencePreferences
import com.musicone.autoMixProgressHandoff
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class MscsMotionSample(val value: Float, val finished: Boolean)

/** 关键帧之间按曲线过渡，进度 0～1。 */
internal fun MscsMotionSpec.valueAt(fraction: Float): Float {
    val position = fraction.coerceIn(0f, 1f)
    val index = keyframes.indexOfLast { it.at <= position }.coerceIn(0, keyframes.lastIndex)
    val from = keyframes[index]
    val to = keyframes.getOrNull(index + 1) ?: return from.value
    val local = (position - from.at) / (to.at - from.at).coerceAtLeast(.0001f)
    return from.value + (to.value - from.value) * timing.curve.easing().transform(local)
}

/** 从开始算起过了多少毫秒时的取值；延迟期间停在起点。 */
internal fun MscsMotionSpec.sample(elapsedMs: Double): MscsMotionSample {
    val time = elapsedMs - timing.delayMs
    if (time < 0.0) return MscsMotionSample(valueAt(0f), false)
    val duration = timing.durationMs.toDouble()
    val cycle = if (duration <= 0.0) Int.MAX_VALUE.toDouble() else kotlin.math.floor(time / duration)
    if (repeat != 0 && cycle >= repeat || duration <= 0.0)
        return MscsMotionSample(valueAt(if (alternate && repeat % 2 == 0 && repeat != 0) 0f else 1f), true)
    val fraction = ((time - cycle * duration) / duration).toFloat()
    return MscsMotionSample(valueAt(if (alternate && cycle.toLong() % 2 == 1L) 1f - fraction else fraction), false)
}

/** 起步到第几毫秒时该有的速度比例；没写加速时长就是原速。 */
internal fun mscsRampSpeed(elapsedMs: Double, rampMs: Int): Float {
    if (rampMs <= 0) return 1f
    val part = (elapsedMs / rampMs).coerceIn(0.0, 1.0).toFloat()
    return part * part * (3f - 2f * part)
}

/** 慢慢转正时转最近的那一侧，不倒着绕回好几圈。 */
internal fun mscsNearestAngle(current: Float, start: Float): Float = start + ((current - start) / 360f).roundToInt() * 360f

@Stable
internal class MscsMotionTrack(val spec: MscsMotionSpec) {
    private val start = spec.valueAt(0f)
    private var elapsed = 0.0
    /** 切歌、换句、点击这类一次性动画没播时停在终点；其余停在起点等条件成立。 */
    var value by mutableFloatStateOf(if (spec.trigger == "track" || spec.trigger == "tap" || spec.trigger == "lyric") spec.sample(Double.MAX_VALUE / 4).value else start)
        private set

    /** 从头播放；上一轮没走完时先把残余差值在短时间内消化掉，不跳变。 */
    suspend fun restart() { elapsed = 0.0; run(value - start) }

    /** 接着上次停下的地方继续。 */
    suspend fun resume() = run(value - spec.sample(elapsed).value)

    fun rewind() {
        elapsed = 0.0
        value = start
        speed = 0f
        rewound++
    }

    /** 换歌时由封面归零的次数；写了换歌等待的动画据此重新等新歌出声。 */
    var rewound by mutableIntStateOf(0)
        private set
    /** 此刻走得多快，1 为原速。 */
    private var speed = 0f

    /** 换歌后慢慢停下，停在当前位置；已经归零的不再多走。 */
    suspend fun coast(rampMs: Int) {
        val from = speed
        if (rampMs <= 0 || ExperiencePreferences.options.reduceMotion) speed = 0f
        var previous = 0L
        while (speed > 0f) {
            val frame = withFrameNanos { it }
            if (speed <= 0f) return
            val step = if (previous == 0L) 0f else (frame - previous) / 1_000_000f
            previous = frame
            elapsed += step * speed
            speed = (speed - from * step / rampMs).coerceAtLeast(0f)
            value = spec.sample(elapsed).value
        }
    }

    /** 从静止加速到原速，接着一直走下去。 */
    suspend fun speedUp(rampMs: Int) = run(value - spec.sample(elapsed).value, rampMs)

    private suspend fun run(residual: Float, rampMs: Int = 0) {
        if (ExperiencePreferences.options.reduceMotion) {
            value = if (spec.repeat == 0) start else spec.sample(Double.MAX_VALUE / 4).value
            return
        }
        var previous = 0L
        var drawn = 0L
        var settled = 0.0
        val looping = spec.repeat == 0
        while (true) {
            val frame = withFrameNanos { it }
            val step = if (previous == 0L) 0.0 else (frame - previous) / 1_000_000.0
            previous = frame
            settled += step
            speed = mscsRampSpeed(settled, rampMs)
            elapsed += step * speed
            val sample = spec.sample(elapsed)
            // 一直循环的动画限到 60 帧，不为匀速转动占满高刷。
            if (!looping || frame - drawn >= LOOP_FRAME_NANOS || drawn == 0L) {
                drawn = frame
                val rest = (1f - (settled / SETTLE_MS).toFloat()).coerceIn(0f, 1f)
                value = sample.value + residual * rest * rest
            }
            if (sample.finished && settled >= SETTLE_MS || sample.finished && residual == 0f) return
        }
    }

    suspend fun stop(reset: Boolean = false) {
        speed = 0f
        if (!spec.resetOnStop && !reset) return
        elapsed = 0.0
        val target = if (spec.property == MscsProperty.ROTATE && spec.repeat == 0) mscsNearestAngle(value, start) else start
        if (!ExperiencePreferences.options.reduceMotion) {
            val duration = if (spec.repeat == 0) RETURN_MS else spec.timing.durationMs
            animate(value, target, animationSpec = tween(duration, easing = spec.timing.curve.takeIf { spec.repeat != 0 }
                ?.easing() ?: MscsCurve.SMOOTH.easing())) { current, _ -> value = current }
        }
        value = start
    }

    private companion object {
        const val LOOP_FRAME_NANOS = 14_000_000L
        const val SETTLE_MS = 280.0
        const val RETURN_MS = 600
    }
}

/** 动画与实时数据合起来的取值；在图层阶段读取，不触发重组。 */
@Stable
internal class MscsMotionValues(private val tracks: List<MscsMotionTrack>, private val specs: List<MscsMotionSpec>,
    private val binds: List<MscsBindSpec>, private val signals: MscsSignals, private val env: MscsEnvironment? = null,
    private val itemSignal: ((String) -> Float?)? = null) {
    val empty = specs.isEmpty() && binds.isEmpty()

    /** 一直在转的唱片此刻转到的角度；换歌时交给离开的那张慢慢转正。 */
    fun spin(): Float {
        var angle = 0f
        specs.forEachIndexed { index, spec -> if (spec.spins) angle += tracks[index].value }
        return angle
    }

    /** 新来的一张从正的位置开始转。 */
    fun rewindSpin() = specs.forEachIndexed { index, spec -> if (spec.spins) tracks[index].rewind() }

    fun of(property: MscsProperty): Float {
        val multiply = property.rest == 1f
        var result = property.rest
        fun add(value: Float) { result = if (multiply) result * value else result + value }
        specs.forEachIndexed { index, spec -> if (spec.property == property) add(tracks[index].value) }
        binds.forEach { if (it.property == property) {
            fun signal(source: String): Float = if (source.startsWith("@state.") && env != null) {
                val name = source.substringAfter("@state.")
                env.runtime.page.travel?.takeIf { t -> t.spec.state == name }?.progress ?: if (name in env.active) 1f else 0f
            } else itemSignal?.invoke(source) ?: env?.runtime?.navigation?.signal(source) ?: env?.runtime?.controls?.read(source) ?: signals.value(source)
            val value = it.expression?.number(::signal) ?: signal(it.source)
            add(it.curve?.at(value) ?: (it.from + (it.to - it.from) * value))
        } }
        return result
    }
}

@Composable
internal fun rememberMscsMotion(extras: MscsElementExtras, env: MscsEnvironment, taps: State<Int>): MscsMotionValues {
    val tracks = extras.motions.mapIndexed { index, spec ->
        androidx.compose.runtime.key(index, spec) { rememberMscsTrack(spec, env, taps) }
    }
    val itemSignal = LocalMscsItemSignals.current
    return remember(extras.motions, extras.binds, env, tracks, itemSignal) { MscsMotionValues(tracks, extras.motions, extras.binds, env.signals, env, itemSignal) }
}

@Composable
private fun rememberMscsTrack(spec: MscsMotionSpec, env: MscsEnvironment, taps: State<Int>): MscsMotionTrack {
    val track = remember { MscsMotionTrack(spec) }
    val latestTaps by rememberUpdatedState(taps)
    LaunchedEffect(track, env) {
        when (spec.trigger) {
            "track" -> snapshotFlow { env.trackKey }.drop(1).collectLatest { if (env.visible) track.restart() }
            "lyric" -> snapshotFlow { env.trackKey to env.lyricIndex }.drop(1).collectLatest { (_, idx) ->
                if (env.visible && idx >= 0) track.restart()
            }
            "tap" -> snapshotFlow { latestTaps.value }.drop(1).collectLatest { track.restart() }
            "shown" -> {
                var played = false
                // 下拉一半又拉回来不算重新展开，完全收起以后才重新准备。
                snapshotFlow { env.shown to env.visible }.collectLatest { (shown, visible) ->
                    if (!visible) { played = false; track.rewind() }
                    else if (shown && !played) { track.restart(); played = true }
                }
            }
            else -> {
                fun holds() = spec.trigger == "always" || mscsConditionHolds(spec.trigger, env.active)
                fun resets() = spec.resetWhen != null && mscsConditionHolds(spec.resetWhen, env.active)
                if (spec.trackStart != null) followMscsTracks(track, spec.trackStart,
                    { MscsTrackMotionState(holds(), env.visible, resets(), env.trackKey) },
                    automixContinue = spec.automixContinue) { id ->
                    env.signals.timeline.value.let { it.trackId == id && it.advancing }
                } else snapshotFlow { Triple(holds(), env.visible, resets()) }.collectLatest { (holds, visible, reset) ->
                    if (!holds) track.stop(reset) else if (visible) track.resume()
                }
            }
        }
    }
    return track
}

internal data class MscsTrackMotionState(val holds: Boolean, val visible: Boolean, val reset: Boolean, val track: String?)

/** 换歌后停着，等新歌出声再按 [start] 的时长起步；暂停恢复、拖进度以及开启 automixContinue 时的自然过渡交接不经过等待。 */
internal suspend fun followMscsTracks(track: MscsMotionTrack, start: MscsTrackStart, state: () -> MscsTrackMotionState,
    automixContinue: Boolean = false, sounding: (String?) -> Boolean) {
    var heard = state().track
    var rewound = track.rewound
    var waiting = false
    snapshotFlow { state() to track.rewound }
        .collectLatest { (now, turns) ->
            val previousTrack = heard
            val trackChanged = now.track != previousTrack
            val seamlessMix = automixContinue && trackChanged && turns == rewound &&
                previousTrack != null && now.track != null && autoMixProgressHandoff(previousTrack, now.track)
            val changed = (trackChanged && !seamlessMix) || turns != rewound
            heard = now.track
            rewound = turns
            // 页面收起时换的歌不用等，展开就照常动。
            waiting = now.visible && (waiting || changed)
            when {
                !now.holds -> track.stop(now.reset)
                !now.visible -> Unit
                !waiting -> track.resume()
                else -> {
                    coroutineScope {
                        launch { track.coast(start.rampMs) }
                        snapshotFlow { sounding(now.track) }.first { it }
                        delay(start.delayMs.toLong())
                    }
                    waiting = false
                    track.speedUp(start.rampMs)
                }
            }
        }
}

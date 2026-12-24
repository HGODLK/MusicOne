package com.musicone.playerstyle

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import com.musicone.ExperiencePreferences
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 曲线名换成缓动；smooth 与宿主 musicMotion 相同。spring 只在支持物理弹簧的地方特殊处理，其余按 smooth。 */
internal fun MscsCurve.easing(): Easing = when (this) {
    MscsCurve.SMOOTH, MscsCurve.SPRING -> CubicBezierEasing(.2f, 0f, 0f, 1f)
    MscsCurve.LINEAR -> LinearEasing
    MscsCurve.EASE_IN -> CubicBezierEasing(.42f, 0f, 1f, 1f)
    MscsCurve.EASE_OUT -> CubicBezierEasing(0f, 0f, .58f, 1f)
    MscsCurve.EASE_IN_OUT -> CubicBezierEasing(.42f, 0f, .58f, 1f)
    MscsCurve.OVERSHOOT -> CubicBezierEasing(.34f, 1.56f, .64f, 1f)
}

/** 没写时间的状态切换用宿主转屏同一根弹簧，中途反向时速度连续。 */
internal fun <T> mscsTransition(timing: MscsTiming?, visibilityThreshold: T? = null): FiniteAnimationSpec<T> = when {
    ExperiencePreferences.options.reduceMotion -> snap()
    timing == null -> spring(1f, PHONE_PLAYER_TURN_STIFFNESS, visibilityThreshold)
    timing.spring != null -> spring(timing.spring.damping ?: 1f, timing.spring.stiffness ?: PHONE_PLAYER_TURN_STIFFNESS, visibilityThreshold)
    timing.bezier != null -> tween(timing.durationMs, timing.delayMs, timing.easing)
    timing.curve == MscsCurve.SPRING -> {
        // 临界阻尼弹簧约 9.2 个时间常数走完，按作者写的时长反推刚度。
        val rate = 9.2f / (timing.durationMs.coerceAtLeast(50) / 1000f)
        spring(1f, rate * rate, visibilityThreshold)
    }
    else -> tween(timing.durationMs, timing.delayMs, timing.easing)
}

/** 这次状态切换对元素而言由哪个条件引起；没有变化返回 null。 */
internal fun mscsChangedCondition(previous: MscsElementExtras?, next: MscsElementExtras?): String? {
    val before = previous?.activeStates?.toSet() ?: return null
    val after = next?.activeStates?.toSet() ?: return null
    return ((before - after) + (after - before)).sortedWith(MSCS_CONDITION_ORDER).lastOrNull()
}

/**
 * 一个元素在同一形态内换位置、换大小的过渡：布局始终给出最终位置，这里只保存还没走完的差值。
 * 差值作用在布局上，开合与转屏读到的就是眼前的位置，途中收起或转屏都能直接接着走。
 */
internal class MscsMorph(private val scope: CoroutineScope) {
    private var target: Rect? = null
    private var generation = -1
    private var handoffGeneration = 0
    private var job: Job? = null
    private var delta by mutableStateOf(Animatable(Rect.Zero, Rect.VectorConverter, SETTLED))

    /** 在测量阶段调用；generation 变化表示这次位置变化来自状态切换，其余变化直接到位。 */
    fun place(next: Rect, generation: Int, spec: () -> FiniteAnimationSpec<Rect>): Rect {
        Snapshot.withoutReadObservation {
            val previous = target
            if (previous != null && previous != next && generation != this.generation) {
                val running = delta
                val from = offset(previous + running.value, next)
                val velocity = running.velocity
                job?.cancel()
                val started = Animatable(from, Rect.VectorConverter, SETTLED)
                delta = started
                job = scope.launch(start = CoroutineStart.UNDISPATCHED) { started.animateTo(Rect.Zero, spec(), velocity) }
            }
            target = next
            this.generation = generation
        }
        val rest = delta.value
        return if (rest == Rect.Zero) next else next + rest
    }

    /** 当前是否还有未走完的状态过渡残差。 */
    val isRunning: Boolean get() = delta.value != Rect.Zero

    /**
     * 仅在进入拖动预览且确实伴随其他状态变化（如 idle 退出）或存在未走完动画残差时调用：
     * 把此刻真实视觉框与跟手起点之间的差值平滑衰减，不丢动画也不瞬移。
     * 普通静止态手势开关歌词不触发本方法，彻底避免误触假弹簧。
     * [positionOnly] 为真时只衔接左上角位移残差（用于单行文字，避免槽框与字框尺寸差异引发假缩放）。
     */
    fun handoff(next: Rect, handoffGen: Int, spec: () -> FiniteAnimationSpec<Rect>, positionOnly: Boolean = false): Rect {
        Snapshot.withoutReadObservation {
            val previous = target
            if (previous != null && handoffGen != this.handoffGeneration) {
                val running = delta
                val rawFrom = offset(previous + running.value, next)
                val from = if (!positionOnly) rawFrom else {
                    // 单行文字在字号缩放估算下可能存在 1~2px 舍入误差；静止且位移极微时不误发弹簧。
                    if (running.value == Rect.Zero && kotlin.math.abs(rawFrom.left) < 3f && kotlin.math.abs(rawFrom.top) < 3f) Rect.Zero
                    else Rect(rawFrom.left, rawFrom.top, rawFrom.left, rawFrom.top)
                }
                if (from != Rect.Zero) {
                    val velocity = if (positionOnly) Rect(running.velocity.left, running.velocity.top, running.velocity.left, running.velocity.top)
                        else running.velocity
                    job?.cancel()
                    val started = Animatable(from, Rect.VectorConverter, SETTLED)
                    delta = started
                    job = scope.launch(start = CoroutineStart.UNDISPATCHED) { started.animateTo(Rect.Zero, spec(), velocity) }
                }
                this.handoffGeneration = handoffGen
            }
        }
        val rest = delta.value
        return if (rest == Rect.Zero) next else next + rest
    }

    /** 读取尚未衰减完的位置与尺寸残差（在布局/图层阶段使用）。 */
    fun residual(): Rect = delta.value

    /** 拖动结束后清除未走完的残余位移，退出预览后由静止布局静默对齐真实 target，不触发二次弹簧。 */
    fun settleResidual() {
        job?.cancel()
        delta = Animatable(Rect.Zero, Rect.VectorConverter, SETTLED)
    }

    /** 转屏或换形态时由逐元素转向接手，剩余差值作废。 */
    fun settle() {
        job?.cancel()
        delta = Animatable(Rect.Zero, Rect.VectorConverter, SETTLED)
        target = null
    }

    private operator fun Rect.plus(other: Rect) = Rect(left + other.left, top + other.top, right + other.right, bottom + other.bottom)
    private fun offset(from: Rect, to: Rect) = Rect(from.left - to.left, from.top - to.top, from.right - to.right, from.bottom - to.bottom)

    private companion object { val SETTLED = Rect(.1f, .1f, .1f, .1f) }
}

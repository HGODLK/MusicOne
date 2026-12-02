package com.musicone

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/** 轻量动画数值容器：由歌词统一帧循环驱动，中途改目标时保留当前值和速度。 */
internal class LyricMotionValue(initialValue: Float) {
    var value by mutableFloatStateOf(initialValue); private set
    var velocity = 0f; private set
    private var target = initialValue
    private var spec: FiniteAnimationSpec<Float>? = null
    private var animation: TargetBasedAnimation<Float, AnimationVector1D>? = null
    private var playTimeNanos = 0L
    val running: Boolean get() = animation != null

    fun retarget(target: Float, spec: FiniteAnimationSpec<Float>, initialVelocity: Float = velocity) {
        if (this.target == target && this.spec == spec && initialVelocity == velocity) return
        this.target = target
        this.spec = spec
        playTimeNanos = 0L
        velocity = initialVelocity
        animation = if (value == target && velocity == 0f) null else TargetBasedAnimation(
            animationSpec = spec,
            typeConverter = Float.VectorConverter,
            initialValue = value,
            targetValue = target,
            initialVelocityVector = AnimationVector1D(velocity),
        )
    }

    fun advance(deltaNanos: Long, finish: Boolean = false) {
        val motion = animation ?: return
        playTimeNanos = if (finish) motion.durationNanos else
            (playTimeNanos + deltaNanos).coerceAtMost(motion.durationNanos)
        value = motion.valueAtExactNanos(playTimeNanos)
        velocity = motion.velocityAtExactNanos(playTimeNanos)
        if (playTimeNanos >= motion.durationNanos) {
            value = target
            velocity = 0f
            animation = null
        }
    }

    fun snapTo(value: Float, velocity: Float = 0f) {
        this.value = value
        this.velocity = velocity
        target = value
        animation = null
        spec = null
    }
}

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * Compose 的弹簧／补间在 getValueFromNanos 里先把时间截成整毫秒：120Hz 每帧 8.333ms 会被算成 8、8、9ms，
 * 每三帧多走 12.5%（90Hz 约每 9 帧多走 9%），滚动看起来一顿一顿。这里按前后两个整毫秒求值再按小数部分插值，
 * 曲线和时长不变，只去掉取整锯齿。
 */
internal fun TargetBasedAnimation<Float, AnimationVector1D>.valueAtExactNanos(playTimeNanos: Long): Float =
    exactNanos(playTimeNanos) { getValueFromNanos(it) }

internal fun TargetBasedAnimation<Float, AnimationVector1D>.velocityAtExactNanos(playTimeNanos: Long): Float =
    exactNanos(playTimeNanos) { getVelocityVectorFromNanos(it).value }

private inline fun TargetBasedAnimation<Float, AnimationVector1D>.exactNanos(playTimeNanos: Long, sample: (Long) -> Float): Float {
    val floor = playTimeNanos / NANOS_PER_MILLI * NANOS_PER_MILLI
    val fraction = (playTimeNanos - floor).toFloat() / NANOS_PER_MILLI
    if (fraction <= 0f || floor + NANOS_PER_MILLI > durationNanos) return sample(playTimeNanos)
    val a = sample(floor)
    return a + (sample(floor + NANOS_PER_MILLI) - a) * fraction
}

package com.musicone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/** 当前实际生效的音量档位与范围；USB 独占退回本地档位时 local 为 true。 */
internal data class MediaVolumeLevel(
    val value: Int,
    val min: Int,
    val max: Int,
    val muted: Boolean,
    val local: Boolean,
) {
    /** 归一化到 0～1 的音量；静音时为 0。 */
    val fraction: Float get() = mediaVolumeFraction(value, min, max, muted)

    fun stepFor(fraction: Float): Int = mediaVolumeStep(fraction, min, max)
}

/** 系统最小音量不为 0 时也把可调档位完整铺满 0～1。 */
internal fun mediaVolumeFraction(value: Int, min: Int, max: Int, muted: Boolean = false): Float {
    if (muted) return 0f
    if (max <= min) return if (value <= 0) 0f else 1f
    return ((value - min).toFloat() / (max - min).toFloat()).coerceIn(0f, 1f)
}

/** 把 0～1 的连续音量换算成最近一档。 */
internal fun mediaVolumeStep(fraction: Float, min: Int, max: Int): Int {
    if (max <= min) return max
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    return min + (clamped * (max - min)).roundToInt().coerceIn(0, max - min)
}

/** 拖动时只在跨档时写入，同一档位不重复写；静音时允许把当前档位再写一次以解除静音。 */
internal class VolumeStepGate {
    private var last = Int.MIN_VALUE

    fun start(level: MediaVolumeLevel) {
        last = if (level.muted) Int.MIN_VALUE else level.value
    }

    fun next(fraction: Float, level: MediaVolumeLevel): Int? {
        val target = level.stepFor(fraction)
        if (target == last) return null
        last = target
        return target
    }

    fun reset() { last = Int.MIN_VALUE }
}

/** 平台音量读写的最小抽象，便于脱离 Android 检查档位换算与去重。 */
internal interface MediaVolumePlatform {
    fun read(): MediaVolumeLevel
    /** 静默写入指定档位；无法改变（如无 USB 本地档位的固定音量设备）时返回 false。 */
    fun writeStep(step: Int): Boolean
    fun startObserving(onChange: () -> Unit)
    fun stopObserving()
}

/**
 * 媒体音量统一入口：系统媒体流和 USB 独占本地档位共用一份状态。
 * 只有真正被音量条或 @volume 信号用到时才注册系统广播与设备监听。
 */
internal class MediaVolumeController(private val platform: MediaVolumePlatform) {
    private val observers = CopyOnWriteArrayList<() -> Unit>()
    private var observing = false
    private val pressed = MutableStateFlow(false)
    private var pressCount = 0

    /** 手指按住或拖动音量条时为真。 */
    val dragging: StateFlow<Boolean> = pressed.asStateFlow()

    fun level(): MediaVolumeLevel = platform.read()

    fun writeStep(step: Int): Boolean = platform.writeStep(step)

    fun addObserver(observer: () -> Unit) {
        if (observers.contains(observer)) return
        observers.addIfAbsent(observer)
        if (!observing) {
            observing = true
            platform.startObserving(::notifyChanged)
        }
    }

    fun removeObserver(observer: () -> Unit) {
        observers.remove(observer)
        if (observing && observers.isEmpty()) {
            observing = false
            platform.stopObserving()
        }
    }

    /** 外部回报或设备切换后让所有监听方重新读取。 */
    fun notifyChanged() {
        observers.toList().forEach { runCatching { it() } }
    }

    fun beginPress() {
        pressCount++
        if (pressCount == 1) pressed.value = true
    }

    fun endPress() {
        if (pressCount <= 0) return
        pressCount--
        if (pressCount == 0) pressed.value = false
    }

    internal fun observerCount(): Int = observers.size

    internal fun observing(): Boolean = observing
}

/** @volume 是否真的需要监听外部变化：只有作品用到且页面可见时才注册。 */
internal fun mscsVolumeSignalActive(used: Boolean, visible: Boolean): Boolean = used && visible

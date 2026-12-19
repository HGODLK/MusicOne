package com.musicone

import kotlin.math.roundToLong

/** 转向只冻结显示时间；恢复时沿现有曲线消除时间差，不改变真实播放时钟。 */
internal class LyricTurnProgress {
    private val lag = LyricMotionValue(0f)
    private var initialized = false
    private var held = false
    private var wasSeeking = false
    private var key: Any? = null
    private var previousNanos = 0L
    private var displayedMs = 0L
    val presenting get() = held || lag.running
    val catchingUp get() = lag.running

    fun sample(realMs: Long, nowNanos: Long, holding: Boolean, resetKey: Any?,
        seeking: Boolean = false, reduceMotion: Boolean = false): Long {
        val real = realMs.coerceAtLeast(0L)
        val elapsed = (nowNanos - previousNanos).coerceAtLeast(0L)
        previousNanos = nowNanos
        // 结束拖动时也重新对齐，取消预览后不能停在拖到的未来位置。
        val reset = !initialized || key != resetKey || seeking || wasSeeking
        wasSeeking = seeking
        if (reset) {
            initialized = true
            key = resetKey
            held = holding
            lag.snapTo(0f)
            displayedMs = real
        } else if (holding) {
            held = true
            lag.snapTo(0f)
        } else if (real < displayedMs) {
            // 同一轮正常播放只等采样追上，回差再大也不能据此判定用户跳转。
            held = false
            lag.snapTo(0f)
        } else if (held) {
            // 首个释放帧仍是刚才所见进度，真实时钟的继续前进随后一起进入追赶。
            held = false
            lag.snapTo((real - displayedMs).toFloat())
            lag.retarget(0f, musicMotion(240))
            if (reduceMotion) { lag.snapTo(0f); displayedMs = real }
        } else {
            lag.advance(elapsed, finish = reduceMotion)
            displayedMs = (real - lag.value.roundToLong()).coerceIn(displayedMs, real)
        }
        return displayedMs
    }
}

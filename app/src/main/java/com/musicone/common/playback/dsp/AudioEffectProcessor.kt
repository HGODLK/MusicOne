package com.musicone

import kotlin.math.abs
import kotlin.math.tanh

/**
 * 音效实时处理（播放线程独占）：按交错双精度样本原地处理。
 * 参数变化（拖滑块、换预设、开关、换设备配置）不直接替换系数，而是新旧两套链并行 20ms 线性交叉，避免咔哒与拉链噪声；
 * 交叉期间再来的变化等这一段结束后再接（每块 10～20ms，拖动时约 50 次/秒刷新）。
 * 全部中性且交叉结束后 idle 为真，输出层直接透传原始字节，保持 Bit-Perfect。
 */
internal class AudioEffectProcessor(private val source: () -> AudioEffectRuntime.Snapshot = { AudioEffectRuntime.snapshot }) {
    private class Stage(val plan: AudioEffectPlan?) {
        /** 每声道每级两个直接型 II 转置状态。 */
        val state: Array<DoubleArray> = Array(plan?.channels ?: 0) { channel -> DoubleArray((plan?.filters?.get(channel)?.size ?: 0) * 2) }

        fun copyStateFrom(other: Stage) {
            for (channel in state.indices) {
                val from = other.state.getOrNull(channel) ?: continue
                System.arraycopy(from, 0, state[channel], 0, minOf(from.size, state[channel].size))
            }
        }

        fun clear() = state.forEach { it.fill(0.0) }

        fun run(samples: DoubleArray, frames: Int) {
            val plan = plan ?: return
            val channels = plan.channels
            if (plan.mono) {
                var i = 0
                repeat(frames) {
                    val m = (samples[i] + samples[i + 1]) * 0.5
                    samples[i] = m
                    samples[i + 1] = m
                    i += 2
                }
            }
            for (channel in 0 until channels) {
                val chain = plan.filters[channel]
                val st = state[channel]
                for (k in chain.indices) {
                    val f = chain[k]
                    val b0 = f.b0; val b1 = f.b1; val b2 = f.b2; val a1 = f.a1; val a2 = f.a2
                    var z1 = st[2 * k]
                    var z2 = st[2 * k + 1]
                    var i = channel
                    repeat(frames) {
                        val x = samples[i]
                        val y = b0 * x + z1
                        z1 = b1 * x - a1 * y + z2
                        z2 = b2 * x - a2 * y
                        samples[i] = y
                        i += channels
                    }
                    // 静音时状态衰减到次正规数会拖慢运算，直接归零
                    st[2 * k] = if (abs(z1) < 1e-25) 0.0 else z1
                    st[2 * k + 1] = if (abs(z2) < 1e-25) 0.0 else z2
                }
                val gain = plan.gains[channel]
                val limit = plan.limiter
                var i = channel
                repeat(frames) {
                    val v = samples[i] * gain
                    samples[i] = if (limit) softLimit(v) else v
                    i += channels
                }
            }
        }
    }

    private var sampleRate = 0
    private var channels = 0
    private var current = Stage(null)
    private var previous: Stage? = null
    private var fadePosition = 0
    private var fadeFrames = 1
    private var appliedVersion = -1L
    private var appliedConfig: AudioEffectConfig? = null
    private var scratch = DoubleArray(0)

    /** 没有任何处理、也不在交叉中：输出层可以原样透传。调用前先 [sync]。 */
    val idle: Boolean get() = previous == null && current.plan == null

    /** 当前方案的自动防削波量（诊断用）。 */
    val autoHeadroomDb: Double get() = current.plan?.autoHeadroomDb ?: 0.0

    fun configure(sampleRate: Int, channels: Int) {
        val config = appliedConfig ?: source().config.also { appliedConfig = it; appliedVersion = source().version }
        if (channels != this.channels) {
            this.sampleRate = sampleRate
            this.channels = channels
            current = Stage(buildAudioEffectPlan(config, sampleRate, channels))
            previous = null
            return
        }
        if (sampleRate != this.sampleRate) {
            // 自然过渡交出下一首等中途换采样率：按新采样率重算系数，沿用滤波状态，不清零（清零会咔一声）
            this.sampleRate = sampleRate
            val next = Stage(buildAudioEffectPlan(config, sampleRate, channels))
            next.copyStateFrom(current)
            current = next
            previous = null
        }
    }

    /** 每块开始时检查参数是否变化；交叉进行中不接新变化。 */
    fun sync() {
        if (previous != null || sampleRate <= 0) return
        val snapshot = source()
        if (snapshot.version == appliedVersion) return
        appliedVersion = snapshot.version
        if (snapshot.config == appliedConfig) return
        appliedConfig = snapshot.config
        val plan = buildAudioEffectPlan(snapshot.config, sampleRate, channels)
        if (plan == null && current.plan == null) return
        val next = Stage(plan)
        next.copyStateFrom(current)
        previous = current
        current = next
        fadePosition = 0
        fadeFrames = (sampleRate * FADE_SECONDS).toInt().coerceAtLeast(1)
    }

    fun process(samples: DoubleArray, frames: Int) {
        val old = previous
        if (old == null) {
            current.run(samples, frames)
            return
        }
        val size = frames * channels
        if (scratch.size < size) scratch = DoubleArray(size + size / 4)
        System.arraycopy(samples, 0, scratch, 0, size)
        old.run(scratch, frames)
        current.run(samples, frames)
        var i = 0
        for (frame in 0 until frames) {
            val t = ((fadePosition + frame).toDouble() / fadeFrames).coerceAtMost(1.0)
            repeat(channels) {
                samples[i] = scratch[i] * (1 - t) + samples[i] * t
                i++
            }
        }
        fadePosition += frames
        if (fadePosition >= fadeFrames) previous = null
    }

    /** 跳转、切歌冲刷：清空滤波状态（不带上一首尾音），交叉直接落到目标。 */
    fun flush() {
        previous = null
        current.clear()
    }

    fun reset() {
        previous = null
        current = Stage(null)
        sampleRate = 0
        channels = 0
        appliedConfig = null
        appliedVersion = -1L
    }

    private companion object {
        const val FADE_SECONDS = 0.02
        /** 软限幅从 -1dBFS 开始弯折，输出不超过满幅。 */
        const val LIMIT_KNEE = 0.891
        fun softLimit(v: Double): Double {
            val a = abs(v)
            if (a <= LIMIT_KNEE) return v
            val bent = LIMIT_KNEE + (1 - LIMIT_KNEE) * tanh((a - LIMIT_KNEE) / (1 - LIMIT_KNEE))
            return if (v < 0) -bent else bent
        }
    }
}

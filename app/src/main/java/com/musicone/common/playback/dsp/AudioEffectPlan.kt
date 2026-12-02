package com.musicone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 一个滤波器的设计参数（与采样率无关）。 */
internal data class AudioEffectFilterSpec(val shape: BiquadShape, val frequency: Double, val gainDb: Double, val q: Double)

/**
 * 某一采样率下的处理方案：先合并单声道，再逐声道级联滤波（均衡在前、分频平衡在后），最后乘声道增益（平衡 × 前置增益）。
 * 为 null 表示全部中性，输出层原样透传。
 */
internal class AudioEffectPlan(
    val channels: Int,
    val mono: Boolean,
    /** [声道][级联序号]。 */
    val filters: Array<Array<BiquadCoefficients>>,
    val gains: DoubleArray,
    val limiter: Boolean,
    /** 自动防削波压低的分贝数（正数），设置页展示用。 */
    val autoHeadroomDb: Double,
)

/** 均衡器部分的滤波器（两声道共用）。 */
internal fun AudioEffectConfig.equalizerFilters(): List<AudioEffectFilterSpec> {
    if (!enabled) return emptyList()
    return when (mode) {
        EqualizerMode.GRAPHIC -> graphicGains.mapIndexedNotNull { index, gain ->
            if (abs(gain) < 0.01) null
            else AudioEffectFilterSpec(BiquadShape.PEAKING, AudioEffectBandFrequencies[index], gain, AudioEffectGraphicQ)
        }
        EqualizerMode.PARAMETRIC -> parametricBands.filter { it.effective }.map {
            AudioEffectFilterSpec(it.type.shape, it.frequency, if (it.type.hasGain) it.gainDb else 0.0, it.q)
        }
    }
}

/** 分频平衡的滤波器：channel 0 为左、1 为右，只衰减被偏离的一侧。 */
internal fun AudioEffectConfig.bandBalanceFilters(channel: Int): List<AudioEffectFilterSpec> {
    if (!bandBalanceEnabled) return emptyList()
    return bandBalance.mapIndexedNotNull { index, offset ->
        // 正值右偏：衰减左声道；负值左偏：衰减右声道
        val cut = when {
            channel == 0 && offset >= 0.01 -> -offset
            channel == 1 && offset <= -0.01 -> offset
            else -> return@mapIndexedNotNull null
        }
        AudioEffectFilterSpec(BiquadShape.PEAKING, AudioEffectBandFrequencies[index], cut, AudioEffectGraphicQ)
    }
}

/** 全局平衡对某一声道的线性增益。 */
internal fun AudioEffectConfig.balanceGain(channel: Int): Double = when {
    channel == 0 && balance > 0 -> 1 - balance
    channel == 1 && balance < 0 -> 1 + balance
    else -> 1.0
}

internal fun buildAudioEffectPlan(config: AudioEffectConfig, sampleRate: Int, channels: Int): AudioEffectPlan? {
    if (sampleRate <= 0 || channels !in 1..2) return null
    val stereo = channels == 2
    // 单声道源没有左右可调，只保留均衡
    val effective = if (stereo) config else config.copy(balance = 0.0, bandBalanceEnabled = false, mono = false)
    if (!effective.processing) return null
    val eqSpecs = effective.equalizerFilters()
    val eq = eqSpecs.map { BiquadDesign.design(it.shape, it.frequency, it.gainDb, it.q, sampleRate) }
    val headroom = if (effective.equalizerActive && effective.clipProtection) max(0.0, peakGainDb(eq, sampleRate)) else 0.0
    val preamp = (if (effective.equalizerActive) effective.preampDb else 0.0) - headroom
    val preampGain = 10.0.pow(preamp / 20)
    val filters = Array(channels) { channel ->
        (eq + effective.bandBalanceFilters(channel).map { BiquadDesign.design(it.shape, it.frequency, it.gainDb, it.q, sampleRate) })
            .toTypedArray()
    }
    val gains = DoubleArray(channels) { channel -> effective.balanceGain(channel) * preampGain }
    val limiter = effective.equalizerActive && effective.clipProtection && effective.preampDb > 0.01
    return AudioEffectPlan(channels, stereo && effective.mono, filters, gains, limiter, headroom)
}

/** 均衡曲线在可闻频段内的最大增益（dB），用于自动前置增益。 */
private fun peakGainDb(filters: List<BiquadCoefficients>, sampleRate: Int): Double {
    if (filters.isEmpty()) return 0.0
    val top = min(20000.0, sampleRate * 0.45)
    val points = 160
    var peak = Double.NEGATIVE_INFINITY
    for (i in 0..points) {
        val hz = 20.0 * exp(ln(top / 20.0) * i / points)
        val w = 2 * PI * hz / sampleRate
        var power = 1.0
        for (filter in filters) power *= filter.magnitudeSquared(w)
        peak = max(peak, 10 * log10(power))
    }
    return peak
}

/**
 * 设置页频响曲线：在给定频率上的增益（dB），用模拟原型计算，与采样率无关。
 * channel 为 null 时只画均衡与前置增益的总曲线；0/1 时叠加该声道的分频平衡与全局平衡。
 */
internal fun AudioEffectConfig.responseDb(frequencies: DoubleArray, channel: Int?): DoubleArray {
    val specs = equalizerFilters() + if (channel != null) bandBalanceFilters(channel) else emptyList()
    val offset = (if (enabled) preampDb else 0.0) +
        if (channel != null) 20 * log10(balanceGain(channel).coerceAtLeast(1e-3)) else 0.0
    return DoubleArray(frequencies.size) { index ->
        var power = 1.0
        for (spec in specs) power *= BiquadDesign.analogMagnitudeSquared(spec.shape, spec.frequency, spec.gainDb, spec.q, frequencies[index])
        10 * log10(power.coerceAtLeast(1e-12)) + offset
    }
}

/** 设置页展示的自动防削波量（按 48k 估算，dB）。 */
internal fun AudioEffectConfig.autoHeadroomDb(): Double =
    if (!equalizerActive || !clipProtection) 0.0
    else max(0.0, peakGainDb(equalizerFilters().map { BiquadDesign.design(it.shape, it.frequency, it.gainDb, it.q, 48000) }, 48000))

package com.musicone

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** 标准 10 段频点：图形均衡与分频段左右平衡共用。 */
internal val AudioEffectBandFrequencies = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
internal const val AudioEffectBandCount = 10
/** 10 段倍频程间隔对应的 Q（一个倍频程带宽）。 */
internal const val AudioEffectGraphicQ = 1.41
internal const val AudioEffectGainRangeDb = 12.0
internal const val AudioEffectPreampRangeDb = 12.0
/** 参数均衡最多频段数。 */
internal const val AudioEffectMaxParametricBands = 20

internal fun audioEffectBandLabel(index: Int): String {
    val hz = AudioEffectBandFrequencies[index]
    return if (hz >= 1000) "${(hz / 1000).roundToInt()}k" else hz.roundToInt().toString()
}

internal enum class EqualizerMode { GRAPHIC, PARAMETRIC }

/** 参数均衡滤波器类型；code 为 Equalizer APO 导出时的写法。 */
internal enum class ParametricFilterType(val label: String, val shape: BiquadShape, val code: String, val hasGain: Boolean) {
    PEAKING("峰值", BiquadShape.PEAKING, "PK", true),
    LOW_SHELF("低架", BiquadShape.LOW_SHELF, "LSC", true),
    HIGH_SHELF("高架", BiquadShape.HIGH_SHELF, "HSC", true),
    LOW_PASS("低通", BiquadShape.LOW_PASS, "LPQ", false),
    HIGH_PASS("高通", BiquadShape.HIGH_PASS, "HPQ", false),
}

internal data class ParametricBand(
    val id: Long,
    val enabled: Boolean = true,
    val type: ParametricFilterType = ParametricFilterType.PEAKING,
    val frequency: Double = 1000.0,
    val gainDb: Double = 0.0,
    val q: Double = 1.0,
) {
    /** 是否真的改变声音：增益型为 0dB 时等同直通。 */
    val effective: Boolean get() = enabled && (!type.hasGain || abs(gainDb) >= 0.01)

    companion object {
        const val MIN_FREQUENCY = 10.0
        const val MAX_FREQUENCY = 24000.0
        const val MAX_GAIN = 20.0
        const val MIN_Q = 0.1
        const val MAX_Q = 20.0
    }
}

/**
 * 一套完整音效配置（按输出设备各存一份）。
 * enabled 只管均衡器（含前置增益）；左右平衡、分频平衡与单声道按各自数值独立生效。
 * 分频平衡数值为 dB 偏移：正值右偏（衰减左声道该频段），负值左偏。
 */
internal data class AudioEffectConfig(
    val enabled: Boolean = false,
    val mode: EqualizerMode = EqualizerMode.GRAPHIC,
    val graphicGains: List<Double> = List(AudioEffectBandCount) { 0.0 },
    val parametricBands: List<ParametricBand> = emptyList(),
    val preampDb: Double = 0.0,
    val clipProtection: Boolean = true,
    /** 当前套用的预设名；手动改动参数后清空，显示为“自定义”。 */
    val presetName: String? = AudioEffectPresets.FLAT_NAME,
    /** 全局左右平衡，-1 全左、1 全右，只衰减对侧。 */
    val balance: Double = 0.0,
    val bandBalanceEnabled: Boolean = false,
    val bandBalance: List<Double> = List(AudioEffectBandCount) { 0.0 },
    val mono: Boolean = false,
) {
    val equalizerActive: Boolean get() = enabled && (abs(preampDb) >= 0.01 || when (mode) {
        EqualizerMode.GRAPHIC -> graphicGains.any { abs(it) >= 0.01 }
        EqualizerMode.PARAMETRIC -> parametricBands.any { it.effective }
    })
    val balanceActive: Boolean get() = abs(balance) >= 0.005
    val bandBalanceActive: Boolean get() = bandBalanceEnabled && bandBalance.any { abs(it) >= 0.01 }

    /** 任一处理生效即不再是 Bit-Perfect；全部中性时输出层原样透传。 */
    val processing: Boolean get() = equalizerActive || balanceActive || bandBalanceActive || mono

    fun toJson(): JSONObject = JSONObject()
        .put("enabled", enabled)
        .put("mode", mode.name)
        .put("graphic", JSONArray(graphicGains))
        .put("parametric", JSONArray(parametricBands.map { it.toJson() }))
        .put("preamp", preampDb)
        .put("clipProtection", clipProtection)
        .put("preset", presetName ?: JSONObject.NULL)
        .put("balance", balance)
        .put("bandBalanceEnabled", bandBalanceEnabled)
        .put("bandBalance", JSONArray(bandBalance))
        .put("mono", mono)

    companion object {
        val DEFAULT = AudioEffectConfig()

        fun fromJson(json: JSONObject?): AudioEffectConfig {
            if (json == null) return DEFAULT
            return AudioEffectConfig(
                enabled = json.optBoolean("enabled", false),
                mode = runCatching { EqualizerMode.valueOf(json.optString("mode")) }.getOrDefault(EqualizerMode.GRAPHIC),
                graphicGains = json.optJSONArray("graphic").toBandList(AudioEffectGainRangeDb),
                parametricBands = json.optJSONArray("parametric")?.let { array ->
                    (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(ParametricBand::fromJson) }
                }.orEmpty().take(AudioEffectMaxParametricBands),
                preampDb = json.optDouble("preamp", 0.0).finiteOr(0.0).coerceIn(-AudioEffectPreampRangeDb, AudioEffectPreampRangeDb),
                clipProtection = json.optBoolean("clipProtection", true),
                presetName = if (json.isNull("preset")) null else json.optString("preset").ifBlank { null },
                balance = json.optDouble("balance", 0.0).finiteOr(0.0).coerceIn(-1.0, 1.0),
                bandBalanceEnabled = json.optBoolean("bandBalanceEnabled", false),
                bandBalance = json.optJSONArray("bandBalance").toBandList(AudioEffectGainRangeDb),
                mono = json.optBoolean("mono", false),
            )
        }
    }
}

internal fun ParametricBand.toJson(): JSONObject = JSONObject()
    .put("id", id).put("enabled", enabled).put("type", type.name)
    .put("frequency", frequency).put("gain", gainDb).put("q", q)

internal fun ParametricBand.Companion.fromJson(json: JSONObject): ParametricBand? {
    val type = runCatching { ParametricFilterType.valueOf(json.optString("type")) }.getOrNull() ?: return null
    return ParametricBand(
        id = json.optLong("id", System.nanoTime()),
        enabled = json.optBoolean("enabled", true),
        type = type,
        frequency = json.optDouble("frequency", 1000.0).finiteOr(1000.0).coerceIn(ParametricBand.MIN_FREQUENCY, ParametricBand.MAX_FREQUENCY),
        gainDb = json.optDouble("gain", 0.0).finiteOr(0.0).coerceIn(-ParametricBand.MAX_GAIN, ParametricBand.MAX_GAIN),
        q = json.optDouble("q", 1.0).finiteOr(1.0).coerceIn(ParametricBand.MIN_Q, ParametricBand.MAX_Q),
    )
}

private fun JSONArray?.toBandList(range: Double): List<Double> = List(AudioEffectBandCount) { index ->
    (this?.optDouble(index, 0.0) ?: 0.0).finiteOr(0.0).coerceIn(-range, range)
}

private fun Double.finiteOr(fallback: Double) = if (isFinite()) this else fallback

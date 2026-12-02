package com.musicone

import java.util.Locale

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/** 导入结果：参数均衡（Filter 行）或图形均衡（GraphicEQ 行插值到 10 段）。 */
internal data class EqualizerImport(
    val mode: EqualizerMode,
    val parametricBands: List<ParametricBand>,
    val graphicGains: List<Double>,
    val preampDb: Double,
    /** 认不出或超出上限而跳过的行数。 */
    val skipped: Int,
) {
    fun applyTo(config: AudioEffectConfig): AudioEffectConfig = when (mode) {
        EqualizerMode.PARAMETRIC -> config.copy(enabled = true, mode = mode, parametricBands = parametricBands,
            preampDb = preampDb, presetName = null)
        EqualizerMode.GRAPHIC -> config.copy(enabled = true, mode = mode, graphicGains = graphicGains,
            preampDb = preampDb, presetName = null)
    }
}

/**
 * AutoEQ／Equalizer APO 文本格式：
 * `Preamp: -6.2 dB`、`Filter 1: ON PK Fc 105 Hz Gain -3.2 dB Q 0.70`、`GraphicEQ: 20 -2.3; 21 -2.1; ...`。
 * 支持 PK/PEQ、LS/LSC、HS/HSC、LP/LPQ、HP/HPQ，带宽可写 Q 或 BW Oct；OFF 的滤波器导入为停用频段。
 */
internal object EqualizerApoFormat {
    private val filterLine = Regex("""^\s*Filter\s*\d*\s*:\s*(ON|OFF)\s+([A-Z]+)(.*)$""", RegexOption.IGNORE_CASE)
    private val preampLine = Regex("""^\s*Preamp\s*:\s*([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val graphicLine = Regex("""^\s*GraphicEQ\s*:(.*)$""", RegexOption.IGNORE_CASE)
    private val fc = Regex("""Fc\s+([-+]?\d+(?:\.\d+)?)\s*Hz""", RegexOption.IGNORE_CASE)
    private val gain = Regex("""Gain\s+([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val q = Regex("""\bQ\s+(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val bw = Regex("""BW\s+Oct\s+(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    /** 解析失败（一个滤波器或 GraphicEQ 都没有）返回 null。 */
    fun parse(text: String): EqualizerImport? {
        var preamp = 0.0
        var skipped = 0
        val bands = ArrayList<ParametricBand>()
        var graphic: List<Pair<Double, Double>>? = null
        var nextId = System.currentTimeMillis()
        text.lineSequence().forEach { raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return@forEach
            preampLine.find(line)?.let { preamp += it.groupValues[1].toDouble(); return@forEach }
            graphicLine.find(line)?.let { graphic = parseGraphic(it.groupValues[1]); return@forEach }
            val match = filterLine.find(line)
            if (match == null) {
                if (line.startsWith("Filter", ignoreCase = true)) skipped++
                return@forEach
            }
            val band = parseFilter(match.groupValues[1].equals("ON", true), match.groupValues[2].uppercase(Locale.US),
                match.groupValues[3], nextId++)
            if (band == null || bands.size >= AudioEffectMaxParametricBands) skipped++ else bands += band
        }
        val clampedPreamp = preamp.coerceIn(-AudioEffectPreampRangeDb, AudioEffectPreampRangeDb)
        if (bands.isNotEmpty()) {
            return EqualizerImport(EqualizerMode.PARAMETRIC, bands, List(AudioEffectBandCount) { 0.0 }, clampedPreamp, skipped)
        }
        val points = graphic?.takeIf { it.isNotEmpty() } ?: return null
        val gains = AudioEffectBandFrequencies.map { hz ->
            interpolateLog(points, hz).coerceIn(-AudioEffectGainRangeDb, AudioEffectGainRangeDb)
        }
        return EqualizerImport(EqualizerMode.GRAPHIC, emptyList(), gains, clampedPreamp, skipped)
    }

    private fun parseFilter(on: Boolean, code: String, rest: String, id: Long): ParametricBand? {
        val type = when (code) {
            "PK", "PEQ", "MODAL" -> ParametricFilterType.PEAKING
            "LS", "LSC", "LSQ" -> ParametricFilterType.LOW_SHELF
            "HS", "HSC", "HSQ" -> ParametricFilterType.HIGH_SHELF
            "LP", "LPQ" -> ParametricFilterType.LOW_PASS
            "HP", "HPQ" -> ParametricFilterType.HIGH_PASS
            else -> return null
        }
        val frequency = fc.find(rest)?.groupValues?.get(1)?.toDouble() ?: return null
        val gainDb = gain.find(rest)?.groupValues?.get(1)?.toDouble() ?: 0.0
        val quality = q.find(rest)?.groupValues?.get(1)?.toDouble()
            ?: bw.find(rest)?.groupValues?.get(1)?.toDouble()?.let(::octavesToQ)
            // APO 中不带 Q 的搁架按 0.71（12dB/oct）、低通高通按巴特沃斯 0.707 处理
            ?: 0.707
        return ParametricBand(
            id = id,
            enabled = on,
            type = type,
            frequency = frequency.coerceIn(ParametricBand.MIN_FREQUENCY, ParametricBand.MAX_FREQUENCY),
            gainDb = if (type.hasGain) gainDb.coerceIn(-ParametricBand.MAX_GAIN, ParametricBand.MAX_GAIN) else 0.0,
            q = quality.coerceIn(ParametricBand.MIN_Q, ParametricBand.MAX_Q),
        )
    }

    private fun parseGraphic(body: String): List<Pair<Double, Double>> = body.split(';').mapNotNull { pair ->
        val parts = pair.trim().split(Regex("\\s+"))
        if (parts.size < 2) return@mapNotNull null
        val hz = parts[0].toDoubleOrNull() ?: return@mapNotNull null
        val db = parts[1].toDoubleOrNull() ?: return@mapNotNull null
        if (hz <= 0) null else hz to db
    }.sortedBy { it.first }

    /** 按对数频率线性插值，两端外延取端点值。 */
    private fun interpolateLog(points: List<Pair<Double, Double>>, hz: Double): Double {
        if (hz <= points.first().first) return points.first().second
        if (hz >= points.last().first) return points.last().second
        val upper = points.indexOfFirst { it.first >= hz }
        val (f1, g1) = points[upper - 1]
        val (f2, g2) = points[upper]
        val t = (ln(hz) - ln(f1)) / (ln(f2) - ln(f1))
        return g1 + (g2 - g1) * t
    }

    private fun octavesToQ(octaves: Double): Double {
        val n = 2.0.pow(octaves)
        return sqrt(n) / (n - 1)
    }

    /** 导出当前均衡为 APO 文本；图形均衡导出为 10 个 Q=1.41 的峰值滤波器。 */
    fun export(config: AudioEffectConfig): String {
        val lines = ArrayList<String>()
        lines += "Preamp: ${format(config.preampDb)} dB"
        val filters = when (config.mode) {
            EqualizerMode.GRAPHIC -> config.graphicGains.mapIndexed { index, gainDb ->
                ParametricBand(index.toLong(), true, ParametricFilterType.PEAKING, AudioEffectBandFrequencies[index], gainDb, AudioEffectGraphicQ)
            }
            EqualizerMode.PARAMETRIC -> config.parametricBands
        }
        filters.forEachIndexed { index, band ->
            val state = if (band.enabled) "ON" else "OFF"
            val gainPart = if (band.type.hasGain) " Gain ${format(band.gainDb)} dB" else ""
            lines += "Filter ${index + 1}: $state ${band.type.code} Fc ${format(band.frequency, 0)} Hz$gainPart Q ${format(band.q, 2)}"
        }
        return lines.joinToString("\n", postfix = "\n")
    }

    private fun format(value: Double, digits: Int = 1): String = String.format(Locale.US, "%.${digits}f", value)
}

package com.musicone

/** 预设：内置预设只含图形均衡增益；用户预设保存完整均衡参数（模式、两套参数与前置增益）。 */
internal data class AudioEffectPreset(
    val name: String,
    val builtIn: Boolean,
    val mode: EqualizerMode,
    val graphicGains: List<Double>,
    val parametricBands: List<ParametricBand> = emptyList(),
    val preampDb: Double = 0.0,
) {
    /** 套用预设：只换均衡参数，左右平衡、单声道与开关状态保留；套用即打开均衡器。 */
    fun applyTo(config: AudioEffectConfig): AudioEffectConfig = if (builtIn) {
        config.copy(enabled = true, mode = EqualizerMode.GRAPHIC, graphicGains = graphicGains, preampDb = preampDb, presetName = name)
    } else {
        config.copy(enabled = true, mode = mode, graphicGains = graphicGains, parametricBands = parametricBands,
            preampDb = preampDb, presetName = name)
    }

    companion object {
        fun capture(name: String, config: AudioEffectConfig) = AudioEffectPreset(name, false, config.mode,
            config.graphicGains, config.parametricBands, config.preampDb)
    }
}

internal object AudioEffectPresets {
    const val FLAT_NAME = "平直"

    val builtIn: List<AudioEffectPreset> = listOf(
        preset(FLAT_NAME, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        preset("低音增强", 5, 4, 2.5, 0, 0, 0, 0, 0, 0, 0),
        preset("人声清晰", -2, -1.5, -1, 0, 1.5, 2.5, 2.5, 1.5, 0, -1),
        preset("明亮通透", 0, 0, 0, 0, 0, 0.5, 1.5, 2.5, 3.5, 4),
        preset("古典", 3, 2, 1, 0, 0, 0, 0, 1, 2, 3),
        preset("摇滚", 3.5, 2.5, 1, 0, -0.5, -0.5, 1, 2, 2.5, 2.5),
        // 深夜：收住两端，降低低频轰鸣和高频刺耳，小音量下也清楚
        preset("深夜", -3.5, -2.5, -1, 0, 1, 1.5, 1, 0, -1.5, -3),
    )

    fun isBuiltInName(name: String) = builtIn.any { it.name == name }

    private fun preset(name: String, vararg gains: Number) =
        AudioEffectPreset(name, true, EqualizerMode.GRAPHIC, gains.map { it.toDouble() })
}

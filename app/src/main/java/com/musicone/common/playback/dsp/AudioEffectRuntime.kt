package com.musicone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 设置页与播放线程之间的音效参数通道（同一进程）。
 * 设置页每次改动发布一份不可变快照，播放线程每块读一次 @Volatile 引用，不跨线程读 Compose 状态。
 */
internal object AudioEffectRuntime {
    class Snapshot(val config: AudioEffectConfig, val version: Long)

    @Volatile var snapshot = Snapshot(AudioEffectConfig.DEFAULT, 0L)
        private set

    private val mutableOutputEligible = MutableStateFlow(true)
    /** 当前输出格式能否处理（杜比、多声道、非 PCM 为否）；没在播放时按可处理算。 */
    val outputEligible = mutableOutputEligible.asStateFlow()

    @Synchronized
    fun publish(config: AudioEffectConfig) {
        if (config == snapshot.config) return
        snapshot = Snapshot(config, snapshot.version + 1)
    }

    fun markOutputEligible(eligible: Boolean) {
        mutableOutputEligible.value = eligible
    }

    /** 音效确实在改写输出（“当前输出”显示非 Bit-Perfect）。 */
    fun processing(config: AudioEffectConfig = snapshot.config): Boolean = config.processing && outputEligible.value
}

/** “当前输出”等状态描述后缀。 */
internal const val AudioEffectNonBitPerfectLabel = "非 Bit-Perfect（音效已开启）"

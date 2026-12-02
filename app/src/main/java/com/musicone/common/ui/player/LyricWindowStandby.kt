package com.musicone

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 屏外预建的下一首歌词窗口：自然过渡保持期间、以及静止播放时为手动切下一首提前准备。
 * 窗口先在屏外组合、测量（不属于当前／退场窗口，按 DETACHED 不绘制），逐帧放行歌词行（见 [LyricRowAdmission]），
 * 切歌时滑动直接接用，避免切歌那几帧集中组合整份歌词列表与逐行排版。
 */
internal class LyricWindowStandby {
    var window by mutableStateOf<LyricWindow?>(null)
        private set

    /** 目标或槽位变化时重建；同一目标重复调用不动已建好的窗口。 */
    fun prepare(target: LyricPresentation, slot: Float, reason: String = "预建下一首歌词窗口") {
        val existing = window
        if (existing != null && existing.presentation.sameLyrics(target) && existing.slot == slot) return
        window = LyricWindow(target, slot).also { it.rowAdmission.restrict() }
        if (MusicOneDiagnostics.enabled) MusicOneDiagnostics.event("歌词", "$reason：${target.id}")
    }

    /**
     * 与本次切歌目标、槽位一致时返回预建窗口（不清空，调用方接为当前窗口后再 [clear]）。
     * 时长等无关字段可能在起播后被播放器修正，只要歌曲与歌词一致就接用并改绑到最新目标。
     */
    fun match(target: LyricPresentation, slot: Float): LyricWindow? =
        window?.takeIf { it.presentation.sameLyrics(target) && it.slot == slot }?.also {
            it.presentation = target
            // 从接手这一刻重新计算准备时限，并补齐尚未放行的歌词行。
            it.preparationBudget.restart()
            it.rowAdmission.admitAll()
        }

    /** 仍对应 [trackId] 时保留（新歌歌词加载期间先不丢弃）。 */
    fun keepsTrack(trackId: String): Boolean = window?.presentation?.id == trackId

    fun clear() { window = null }
}

private fun LyricPresentation.sameLyrics(other: LyricPresentation): Boolean =
    id == other.id && source == other.source && lyrics == other.lyrics && retryable == other.retryable && timing == other.timing

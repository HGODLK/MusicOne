package com.musicone.playerpage

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** 播放页数据契约：只保留 MSCS 与经典页仍在使用的读取能力。 */
internal enum class PlayerLyricsState { LOADING, READY, RETRYABLE, UNAVAILABLE }

internal data class PlayerLyricWord(val startMs: Long, val endMs: Long, val text: String)

internal data class PlayerLyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val words: List<PlayerLyricWord> = emptyList(),
    val transliteration: String? = null,
)

internal data class PlayerLyrics(
    val trackId: String,
    val state: PlayerLyricsState,
    val lines: List<PlayerLyricLine>,
    val lineLeadMs: Long = 0,
    val wordLeadMs: Long = 0,
)

internal interface PlayerLyricsDataAccess {
    val lyricsData: PlayerLyrics
}

internal data class PlayerAudioInfo(
    val codec: String?,
    val sampleRate: Int,
    val bitDepth: Int,
    val bitrate: Int,
    val summary: String,
    val output: String?,
)

internal interface PlayerAudioInfoAccess {
    val audioInfo: PlayerAudioInfo?
}

internal interface PlayerBackdropAccess {
    @Composable fun Backdrop(modifier: Modifier)
}

internal interface PlayerAudioLevels {
    val level: Float
    val bass: Float
    val mid: Float
    val treble: Float
    val bandCount: Int
    fun band(index: Int): Float
}

internal interface PlayerTilt {
    val x: Float
    val y: Float
}

internal interface PlayerClockAccess {
    @Composable fun rememberClock(smooth: Boolean): PlayerClock
    @Composable fun Clock(modifier: Modifier, color: Color?)
}

internal interface PlayerClock {
    val epochMillis: Long
    val hourTurn: Float
    val minuteTurn: Float
    val secondTurn: Float
}

internal fun PlayerPageContext.lyricsDataOrNull(): PlayerLyrics? =
    (this as? PlayerLyricsDataAccess)?.lyricsData

internal fun PlayerPageContext.audioInfoAccessOrNull(): PlayerAudioInfoAccess? =
    this as? PlayerAudioInfoAccess

internal fun PlayerPageContext.backdropOrNull(): PlayerBackdropAccess? =
    this as? PlayerBackdropAccess

internal fun PlayerPageContext.clockOrNull(): PlayerClockAccess? =
    this as? PlayerClockAccess
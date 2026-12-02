package com.musicone

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/** 播放器关键状态进入诊断时间线，便于把掉帧、内存变化和切歌、缓冲对上。 */
internal object DiagnosticsPlayerListener : Player.Listener {
    override fun onIsPlayingChanged(isPlaying: Boolean) {
        MusicOneDiagnostics.flag(DiagFlag.PLAYING, isPlaying)
        MusicOneDiagnostics.event("播放") { if (isPlaying) "开始播放" else "停止播放" }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        MusicOneDiagnostics.event("播放") {
            val why = when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "自动"
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "跳转"
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "单曲循环"
                else -> "播放列表变化"
            }
            "切歌（$why）：${mediaItem?.mediaMetadata?.title ?: mediaItem?.mediaId ?: "无"}"
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        MusicOneDiagnostics.event("播放") {
            "播放器状态 " + when (playbackState) {
                Player.STATE_IDLE -> "空闲"
                Player.STATE_BUFFERING -> "缓冲"
                Player.STATE_READY -> "就绪"
                else -> "结束"
            }
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        MusicOneDiagnostics.event("播放") { "跳转 ${oldPosition.positionMs}ms → ${newPosition.positionMs}ms" }
    }

    override fun onPlayerError(error: PlaybackException) {
        MusicOneDiagnostics.event("播放") { "播放错误：${error.errorCodeName} ${error.message}" }
    }
}

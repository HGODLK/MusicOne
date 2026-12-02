package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow

/** 把播放页与歌词开合状态同步成诊断标记；只读状态，不参与布局、绘制或动画。 */
@Composable
internal fun PlayerDiagnosticsProbe(motion: PageMotion, lyrics: PhoneLyricsMotion, lyricsRequested: Boolean, queueVisible: Boolean) {
    if (!MusicOneDiagnostics.enabled) return
    val visible = LocalPlayerVisible.current
    val requested by rememberUpdatedState(lyricsRequested)
    val shown by rememberUpdatedState(visible)
    val queue by rememberUpdatedState(queueVisible)
    LaunchedEffect(motion, lyrics) {
        var lastLyrics: Boolean? = null
        var lastShown: Boolean? = null
        snapshotFlow {
            val moving = motion.phase == MotionPhase.PREPARING || motion.phase == MotionPhase.MOVING || motion.phase == MotionPhase.DRAGGING
            val lyricMoving = lyrics.dragging || lyrics.lyricsProgress != 0f && lyrics.lyricsProgress != 1f
            val lyricsOpen = requested && shown
            intArrayOf(if (shown) 1 else 0, if (moving) 1 else 0, if (lyricsOpen) 1 else 0, if (lyricMoving) 1 else 0, if (queue) 1 else 0)
                .joinToString("")
        }.collect { bits ->
            MusicOneDiagnostics.flag(DiagFlag.PLAYER_VISIBLE, bits[0] == '1')
            MusicOneDiagnostics.flag(DiagFlag.PLAYER_MOVING, bits[1] == '1')
            MusicOneDiagnostics.flag(DiagFlag.LYRICS_OPEN, bits[2] == '1')
            MusicOneDiagnostics.flag(DiagFlag.LYRICS_MOVING, bits[3] == '1')
            MusicOneDiagnostics.flag(DiagFlag.QUEUE_VISIBLE, bits[4] == '1')
            val playerShown = bits[0] == '1'
            // 播放页内容随打开才挂载，首次观察到可见也算一次打开
            if (lastShown != playerShown && (lastShown != null || playerShown)) MusicOneDiagnostics.event("播放页") { if (playerShown) "打开播放页" else "收起播放页" }
            lastShown = playerShown
            val open = bits[2] == '1'
            if (lastLyrics != null && lastLyrics != open) MusicOneDiagnostics.event("歌词") { if (open) "打开歌词" else "收起歌词" }
            lastLyrics = open
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            MusicOneDiagnostics.flag(DiagFlag.PLAYER_VISIBLE, false)
            MusicOneDiagnostics.flag(DiagFlag.PLAYER_MOVING, false)
            MusicOneDiagnostics.flag(DiagFlag.LYRICS_OPEN, false)
            MusicOneDiagnostics.flag(DiagFlag.LYRICS_MOVING, false)
        }
    }
}

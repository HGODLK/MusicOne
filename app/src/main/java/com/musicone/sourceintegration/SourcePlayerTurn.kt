package com.musicone.sourceintegration

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.musicone.PageMotion
import com.musicone.PhoneCustomPlayerTurn
import com.musicone.PhonePlayerPresentation

/** 数据播放器的转屏交接：旧歌词画面随转屏弹簧淡出，由宿主外层统一注册转屏回调。 */
@Composable
internal fun rememberSourcePlayerTurn(presentation: PhonePlayerPresentation?, motion: PageMotion): HostLyricsTurn? {
    val scope = rememberCoroutineScope()
    val lyrics = remember(scope, presentation, motion) {
        if (presentation == null) null else HostLyricsTurn(scope)
    }
    DisposableEffect(presentation, lyrics) {
        val handler = lyrics?.let { PhoneCustomPlayerTurn { _, allowed, change -> it.rotate(allowed, change) } }
        presentation?.customTurn = handler
        onDispose { if (presentation?.customTurn === handler) presentation?.customTurn = null }
    }
    return lyrics
}
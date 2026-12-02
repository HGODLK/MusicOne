package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** 未放行歌词行的占位高度；窗口在屏外不可见，只需让列表按大致行数组合。 */
internal val LYRIC_ROW_PLACEHOLDER_HEIGHT = 72.dp

/** 当前歌稳定播放后等这么久再预建，让切歌、入场与首屏对齐的工作先收尾。 */
private const val NEXT_LYRIC_PREBUILD_DELAY_MS = 1_500L

/**
 * 手动切下一首的歌词窗口预建：歌词页可见、窗口静止、不在自然过渡保持中时，
 * 读取下一首的缓存歌词，在屏外逐帧建好窗口（见 [LyricWindowStandby]、[LyricRowAdmission]）。
 * 下一首没有缓存歌词时不预建，切歌照常现建。上一首不预建。
 */
@Composable
internal fun PrebuildNextLyricWindow(
    viewModel: MusicPlaybackRuntime,
    standby: LyricWindowStandby,
    currentId: String?,
    idle: () -> Boolean,
    nextSlot: () -> Float?,
    lineTimes: () -> List<Long>,
) {
    val latestIdle by rememberUpdatedState(idle)
    val latestSlot by rememberUpdatedState(nextSlot)
    LaunchedEffect(currentId) {
        if (currentId == null) return@LaunchedEffect
        snapshotFlow { latestIdle() }.collectLatest { ready ->
            if (!ready) return@collectLatest
            delay(NEXT_LYRIC_PREBUILD_DELAY_MS)
            val next = withContext(Dispatchers.IO) { viewModel.upcomingTrackWithCachedLyrics() } ?: return@collectLatest
            if (next.id == currentId || !latestIdle()) return@collectLatest
            val presentation = lyricPresentationRequest(next, LyricLoadState.READY, TrackTransitionDirection.NEXT)
                .presentation ?: return@collectLatest
            // 避开切句滚动：等到上一句已滚完、下一句还要一会儿才到时再建，两者不挤在同几帧里。
            viewModel.awaitLyricQuietGap(lineTimes())
            if (!latestIdle()) return@collectLatest
            val slot = latestSlot() ?: return@collectLatest
            standby.prepare(presentation, slot, "预建手动下一首歌词窗口")
        }
    }
    // 预建窗口逐帧放行歌词行；接用时会立即全部放行。
    val window = standby.window
    LaunchedEffect(window) { window?.rowAdmission?.grow(window.presentation.lyrics.size + 2) }
}

/** 上一句开始后至少这么久（切句滚动已收尾）才预建。 */
private const val LYRIC_QUIET_AFTER_LINE_MS = 600L
/** 距下一句至少这么久才预建；逐帧放行约十帧，远小于这个间隔。 */
private const val LYRIC_QUIET_BEFORE_LINE_MS = 1_000L
/** 一直等不到空档（如密集说唱）时最多等这么久，之后照常预建。 */
private const val LYRIC_QUIET_MAX_WAIT_MS = 8_000L

/** 等到当前歌词处在两句之间的空档；没有歌词或无法取得进度时直接返回。 */
internal suspend fun MusicPlaybackRuntime.awaitLyricQuietGap(lineTimes: List<Long>) {
    if (lineTimes.isEmpty()) return
    val started = android.os.SystemClock.elapsedRealtime()
    while (android.os.SystemClock.elapsedRealtime() - started < LYRIC_QUIET_MAX_WAIT_MS) {
        val position = currentLyricPositionMs() ?: return
        if (lyricQuietGap(lineTimes, position)) return
        delay(100)
    }
}

/** 位置是否处在“上一句已滚完、下一句还早”的空档。 */
internal fun lyricQuietGap(lineTimes: List<Long>, positionMs: Long): Boolean {
    val previous = lineTimes.lastOrNull { it <= positionMs }
    val next = lineTimes.firstOrNull { it > positionMs }
    return (previous == null || positionMs - previous >= LYRIC_QUIET_AFTER_LINE_MS) &&
        (next == null || next - positionMs >= LYRIC_QUIET_BEFORE_LINE_MS)
}

private fun MusicPlaybackRuntime.currentLyricPositionMs(): Long? {
    val track = state.value.currentTrack ?: return null
    val progress = playbackProgress.value.takeIf { it.trackId == track.id } ?: return null
    val activity = playbackActivity.value
    return continuousLyricPosition(progress.positionMs, progress.sampledAtMs, android.os.SystemClock.elapsedRealtime(),
        activity.advancing && activity.trackId == track.id, seeking = false, track.durationMs)
}

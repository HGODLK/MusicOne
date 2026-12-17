package com.musicone

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

/** 一个歌词窗口共用一个帧循环，采样时间来自播放器，暂停和预览不自行推进。 */
@Composable
internal fun rememberContinuousLyricClock(
    progressMs: () -> Long,
    sampledAtMs: () -> Long,
    advancing: () -> Boolean,
    seeking: () -> Boolean,
    durationMs: Long,
    enabled: Boolean,
    turnHeld: Boolean = false,
    resetKey: Any? = null,
): () -> Long {
    val latestPosition by rememberUpdatedState(progressMs)
    val latestSample by rememberUpdatedState(sampledAtMs)
    val latestAdvancing by rememberUpdatedState(advancing)
    val latestSeeking by rememberUpdatedState(seeking)
    val latestDuration by rememberUpdatedState(durationMs)
    val latestHeld by rememberUpdatedState(turnHeld)
    val presentation = remember { LyricTurnProgress() }
    val readPosition = remember {
        { continuousLyricPosition(latestPosition(), latestSample(), SystemClock.elapsedRealtime(),
            latestAdvancing(), latestSeeking(), latestDuration) }
    }
    val latestEnabled by rememberUpdatedState(enabled)
    val frameClock = LocalLyricAnimationClock.current
    val position = remember { mutableLongStateOf(Snapshot.withoutReadObservation { readPosition() }) }
    val live = remember { mutableStateOf(false) }
    // 出声与否、播放器报时都在这里订阅，只重启时钟，不让整块歌词跟着重组。
    LaunchedEffect(enabled, turnHeld, resetKey) {
        snapshotFlow { (latestAdvancing() && !latestSeeking()) to latestSample() }.collectLatest { (running, _) ->
            fun sample() = presentation.sample(readPosition(), SystemClock.elapsedRealtimeNanos(), turnHeld,
                resetKey, latestSeeking(), ExperiencePreferences.options.reduceMotion)
            position.longValue = sample()
            live.value = running
            if (enabled && running || presentation.catchingUp) withContext(frameClock ?: EmptyCoroutineContext) {
                while (isActive && (enabled && running || presentation.catchingUp)) withFrameNanos { position.longValue = sample() }
            }
        }
    }
    return remember(position) {
        { if (latestHeld || presentation.presenting || latestEnabled && live.value) position.longValue else readPosition() }
    }
}

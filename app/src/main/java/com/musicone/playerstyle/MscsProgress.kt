package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerInputScope
import com.musicone.PlayerProgressMotionState
import com.musicone.PROGRESS_SAMPLE_MS
import com.musicone.playerProgressClamp
import com.musicone.playerProgressFraction
import com.musicone.PlayerOverscrollState
import com.musicone.PlayerOverscrollStyle
import com.musicone.rememberPlayerProgressMotion
import com.musicone.sourceintegration.PLAYER_PROGRESS_LYRIC_WAIT_MS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val MSCS_SEEK_MIN_MS = 240
internal const val MSCS_SEEK_MAX_MS = 420
/** 落点占位只在始终没有确认时兜底：点击路径最多等歌词 120ms 再跳转，进度采样周期 1s。 */
internal const val MSCS_SEEK_HOLD_FALLBACK_MS = PLAYER_PROGRESS_LYRIC_WAIT_MS + PROGRESS_SAMPLE_MS

/** 点击跳转的平滑时长：按跳转距离从 240ms 放长到最多约 420ms。 */
internal fun mscsSeekDurationMs(from: Float, to: Float): Int {
    val distance = abs(playerProgressClamp(to) - playerProgressClamp(from))
    return (MSCS_SEEK_MIN_MS + (MSCS_SEEK_MAX_MS - MSCS_SEEK_MIN_MS) * distance).roundToInt()
}

/**
 * 到达判定容差：权威位置按 [PROGRESS_SAMPLE_MS]（1s，亦与播放位置归属的 1s 容差一致）周期采样，
 * 一次采样内最多前进一个采样周期；折算为轨道比例，并限制不超过半条轨道，短歌和 0%/100% 两端不会互相误判。
 */
internal fun mscsSeekConfirmTolerance(durationMs: Long): Float {
    if (durationMs <= 0L) return 0f
    return (minOf(PROGRESS_SAMPLE_MS, durationMs).toFloat() / durationMs).coerceAtMost(.5f)
}

/** 占位期间判断权威位置是否已到达目标；仍停在跳转前旧位置的回传不算到达。 */
internal fun mscsSeekReached(observed: Float, target: Float, origin: Float?, durationMs: Long): Boolean {
    val tolerance = mscsSeekConfirmTolerance(durationMs)
    if (abs(observed - target) > tolerance) return false
    if (origin != null && abs(origin - target) > 1e-4f) {
        // 离跳转前旧位置比离目标更近时按旧位置回传处理，短歌下也不把旧位置当成到达。
        if (abs(observed - origin) < abs(observed - target)) return false
    }
    return true
}

/** 提交进度跳转；歌曲、播放轮次或页面状态已变化时视为失败。 */
internal fun mscsCommitProgress(env: MscsEnvironment, trackId: String, value: Float): Boolean {
    val now = env.context.timeline
    if (now.trackId != trackId || !env.context.transition.interactive || now.durationMs <= 0L) return false
    val position = (playerProgressClamp(value) * now.durationMs).toLong().coerceIn(0L, now.durationMs)
    return runCatching { env.context.actions.seekTo(now.trackId, now.generation, position) }.isSuccess
}

/** 圆环与竖向进度条共用的跳转、落点占位和橡皮筋收尾。 */
@Stable
internal class MscsProgressSeek internal constructor(
    private val motion: PlayerProgressMotionState,
    private val scope: CoroutineScope,
) {
    var dragged by mutableStateOf<Float?>(null)
        private set
    val overscroll = PlayerOverscrollState(scope)
    private var animationJob: Job? = null
    private var holdJob: Job? = null
    private var holdToken = 0L
    private var holdTarget: Float? = null
    private var holdOrigin: Float? = null
    private var holdTrackId: String? = null
    private var holdGeneration: Long? = null
    private var holdDurationMs = 0L
    private var holdConfirmed = false
    private var lastTrackId: String? = null
    private var lastGeneration: Long? = null
    private var lastFraction = 0f

    val dragging: Boolean get() = dragged != null
    fun fraction(): Float = playerProgressClamp(dragged ?: motion.value)

    private fun clearHold() {
        holdJob?.cancel()
        holdJob = null
        holdToken = 0L
        holdConfirmed = false
        holdTarget = null
        holdOrigin = null
        holdTrackId = null
        holdGeneration = null
        motion.clearHold()
    }

    private fun releaseHoldNow(token: Long) {
        if (token == 0L || token != holdToken) return
        holdJob?.cancel()
        holdJob = null
        holdToken = 0L
        holdConfirmed = false
        holdTarget = null
        holdOrigin = null
        holdTrackId = null
        holdGeneration = null
        motion.releaseHold(token)
    }

    private fun startHold(target: Float, origin: Float, trackId: String, generation: Long, durationMs: Long): Long {
        clearHold()
        val token = motion.holdAt(target)
        holdToken = token
        holdTarget = target
        val observed = lastFraction.takeIf { lastTrackId == trackId && lastGeneration == generation }
        holdOrigin = observed ?: origin
        holdTrackId = trackId
        holdGeneration = generation
        holdDurationMs = durationMs
        holdConfirmed = observed != null && mscsSeekReached(observed, target, holdOrigin, durationMs)
        holdJob = scope.launch {
            delay(MSCS_SEEK_HOLD_FALLBACK_MS)
            releaseHoldNow(token)
        }
        return token
    }

    /** 权威进度更新：同一首歌、同一播放轮次到达目标附近就确认，旧位置回传继续占住。 */
    fun observe(trackId: String, positionMs: Long, durationMs: Long, generation: Long) {
        val fraction = playerProgressFraction(positionMs, durationMs)
        lastTrackId = trackId
        lastGeneration = generation
        lastFraction = fraction
        val token = holdToken
        if (token == 0L) return
        if (trackId != holdTrackId || generation != holdGeneration) {
            releaseHoldNow(token)
            return
        }
        if (holdConfirmed) return
        val target = holdTarget ?: return
        if (!mscsSeekReached(fraction, target, holdOrigin, holdDurationMs)) return
        holdConfirmed = true
        // 动画还没走完时只记下确认，动画结束直接放行，不再额外等保底。
        if (!motion.hasPendingSeek()) releaseHoldNow(token)
    }

    fun beginDrag(value: Float, rawOverscroll: Float, style: PlayerOverscrollStyle?) {
        animationJob?.cancel()
        animationJob = null
        clearHold()
        motion.abandonSeek()
        dragged = playerProgressClamp(value)
        overscroll.pull(rawOverscroll, style)
    }

    fun dragTo(value: Float, rawOverscroll: Float, style: PlayerOverscrollStyle?) {
        dragged = playerProgressClamp(value)
        overscroll.pull(rawOverscroll, style)
    }

    fun endDrag(value: Float, origin: Float, trackId: String, generation: Long, durationMs: Long, commit: () -> Boolean) {
        val target = playerProgressClamp(value)
        animationJob?.cancel()
        animationJob = null
        // 拖动预览还在时先提交，再让 motion 落到手指位置，松手这一帧不会退回旧进度。
        val committed = runCatching(commit).getOrDefault(false)
        overscroll.release()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            motion.snapTo(target)
            dragged = null
            if (!committed) {
                clearHold()
                motion.abandonSeek()
                return@launch
            }
            val token = startHold(target, origin, trackId, generation, durationMs)
            if (holdConfirmed && !motion.hasPendingSeek()) releaseHoldNow(token)
        }
    }

    fun tap(value: Float, origin: Float, trackId: String, generation: Long, durationMs: Long, commit: () -> Boolean) {
        val target = playerProgressClamp(value)
        animationJob?.cancel()
        animationJob = null
        clearHold()
        dragged = null
        val revision = motion.beginSeek(target)
        val duration = mscsSeekDurationMs(motion.value, target)
        val committed = runCatching(commit).getOrDefault(false)
        if (!committed) {
            motion.abandonSeek()
            return
        }
        val token = startHold(target, origin, trackId, generation, durationMs)
        animationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!motion.animateSeek(revision, duration)) {
                if (holdToken == token) clearHold()
            } else if (holdToken == token && holdConfirmed) {
                releaseHoldNow(token)
            }
        }
    }

    fun cancelDrag() {
        if (dragged == null) return
        dragged = null
        overscroll.release()
    }

    fun resetForTrack() {
        animationJob?.cancel()
        animationJob = null
        clearHold()
        motion.abandonSeek()
        dragged = null
        overscroll.release()
    }

    fun dispose() {
        animationJob?.cancel()
        clearHold()
        overscroll.dispose()
    }
}

@Composable
internal fun rememberMscsProgressSeek(env: MscsEnvironment): MscsProgressSeek =
    env.live?.seek ?: newMscsProgressSeek(env)

@Composable
internal fun newMscsProgressSeek(env: MscsEnvironment): MscsProgressSeek {
    val timeline = env.signals.timeline.value
    val pageVisible by remember(env) { androidx.compose.runtime.derivedStateOf { env.visible } }
    val motion = rememberPlayerProgressMotion(timeline.trackId, timeline.positionMs, timeline.durationMs,
        timeline.advancing, timeline.switching, active = pageVisible)
    val scope = rememberCoroutineScope()
    val seek = remember(motion, scope) { MscsProgressSeek(motion, scope) }
    LaunchedEffect(seek, timeline.trackId) { seek.resetForTrack() }
    LaunchedEffect(seek, timeline) {
        // 播放轮次可能与旧时间线合并，这里每次更新都读最新代际。
        seek.observe(timeline.trackId, timeline.positionMs, timeline.durationMs,
            env.playback.playbackProgress.value.generation)
    }
    DisposableEffect(seek) { onDispose { seek.dispose() } }
    return seek
}

/** 圆环与竖向进度条共用的按压、拖动、松手与点按流程。 */
internal suspend fun PointerInputScope.mscsProgressGesture(
    latest: State<MscsEnvironment>,
    seek: MscsProgressSeek,
    overscroll: () -> PlayerOverscrollStyle?,
    rawFraction: (Offset, Size) -> Float,
    adjust: (Float, Float) -> Float = { _, next -> next },
    onSeeking: (Boolean) -> Unit = {},
) {
    var trackId = ""
    var generation = 0L
    var durationMs = 0L
    var origin = 0f
    mscsSliderGesture(
        canStart = { latest.value.context.transition.interactive },
        overscroll = overscroll,
        rawFraction = rawFraction,
        adjust = adjust,
        onDown = {
            val start = latest.value.context.timeline
            trackId = start.trackId
            generation = start.generation
            durationMs = start.durationMs
            origin = playerProgressFraction(start.positionMs, start.durationMs)
        },
        onBeginDrag = { value, rawOverscroll, style -> seek.beginDrag(value, rawOverscroll, style) },
        onDrag = { value, rawOverscroll, style -> seek.dragTo(value, rawOverscroll, style) },
        onMoved = { value ->
            onSeeking(true)
            if (durationMs > 0) runCatching {
                latest.value.context.actions.seekPreviewOrNull()
                    ?.previewSeek(trackId, generation, (value * durationMs).toLong())
            }
        },
        onEndDrag = { value ->
            onSeeking(false)
            seek.endDrag(value, origin, trackId, generation, durationMs) {
                mscsCommitProgress(latest.value, trackId, value)
            }
            runCatching { latest.value.context.actions.seekPreviewOrNull()?.previewSeek(trackId, generation, null) }
        },
        onTap = { value ->
            onSeeking(false)
            seek.tap(value, origin, trackId, generation, durationMs) {
                mscsCommitProgress(latest.value, trackId, value)
            }
        },
        onCancel = { moved ->
            onSeeking(false)
            seek.cancelDrag()
            if (moved) runCatching { latest.value.context.actions.seekPreviewOrNull()?.previewSeek(trackId, generation, null) }
        },
    )
}

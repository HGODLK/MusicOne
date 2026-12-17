package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

@Stable
internal class PlayerProgressMotionState(initialValue: Float) {
    private val progress = Animatable(initialValue.coerceIn(0f, 1f))
    var seekRevision by mutableLongStateOf(0L)
        private set
    /** 占用或释放进度期间递增，让同步协程在占用结束后重新评估是否跟随播放位置。 */
    var stateRevision by mutableLongStateOf(0L)
        private set
    private var pendingSeek: Pair<Long, Float>? = null
    /** 跳转落点占位：缓冲期旧进度回传时先停在目标位置，不让进度条倒退。 */
    private var holdSeek: Float? = null
    private var holdRevision = 0L
    private var resetJob: Job? = null
    private var interactionAnimations = 0
    val interacting: Boolean get() = interactionAnimations > 0 || resetJob?.isActive == true
    val value: Float get() = progress.value
    val holding: Boolean get() = holdSeek != null

    internal suspend fun snapTo(value: Float) {
        cancelReset()
        pendingSeek = null
        holdSeek = null
        progress.snapTo(value.coerceIn(0f, 1f))
    }

    internal fun beginSeek(value: Float): Long {
        cancelReset()
        val revision = ++seekRevision
        pendingSeek = revision to value.coerceIn(0f, 1f)
        holdSeek = null
        holdRevision++
        return revision
    }

    internal fun hasPendingSeek(): Boolean = pendingSeek != null

    /** 占住跳转落点；返回的凭据用于只释放自己那次占位。 */
    internal fun holdAt(value: Float): Long {
        holdSeek = value.coerceIn(0f, 1f)
        holdRevision++
        return holdRevision
    }

    internal fun releaseHold(revision: Long) {
        if (holdRevision != revision || holdSeek == null) return
        holdSeek = null
        stateRevision++
    }

    internal fun clearHold() {
        if (holdSeek == null) return
        holdSeek = null
        holdRevision++
    }

    /** 放弃当前跳转（新拖动、切歌或 seek 失败时调用），后续同步重新跟随真实进度。 */
    internal fun abandonSeek() {
        cancelReset()
        pendingSeek = null
        holdSeek = null
        holdRevision++
        stateRevision++
    }

    internal suspend fun animateSeek(revision: Long, durationMs: Int = 240): Boolean {
        val target = pendingSeek?.takeIf { it.first == revision }?.second ?: return false
        interactionAnimations++
        var completed = false
        try {
            progress.animateTo(target, musicMotion(durationMs))
            completed = pendingSeek?.first == revision
        } finally {
            interactionAnimations--
            if (pendingSeek?.first == revision) pendingSeek = null
        }
        return completed
    }

    internal fun requestReset(scope: CoroutineScope) {
        cancelReset()
        clearHold()
        resetJob = scope.launch { progress.animateTo(0f, musicMotion(220)) }
    }

    /**
     * 自然过渡交接：从上一首的位置平滑接到下一首的真实位置。与归零一样独立于采样任务存活，
     * 否则每秒的进度回传会打断动画并因偏差过大直接跳变。
     */
    internal fun requestHandoff(scope: CoroutineScope, value: Float) {
        cancelReset()
        pendingSeek = null
        clearHold()
        resetJob = scope.launch { progress.animateTo(value.coerceIn(0f, 1f), musicMotion(AUTOMIX_HANDOFF_MS)) }
    }

    internal suspend fun awaitReset() { resetJob?.join() }

    private fun cancelReset() { resetJob?.cancel(); resetJob = null }

    internal suspend fun alignTo(value: Float, durationMs: Int) {
        interactionAnimations++
        try { progress.animateTo(value.coerceIn(0f, 1f), musicMotion(durationMs)) }
        finally { interactionAnimations-- }
    }

    internal suspend fun advanceTo(value: Float, durationMs: Int) {
        progress.animateTo(
            value.coerceIn(0f, 1f),
            tween(durationMs.coerceAtLeast(1), easing = LinearEasing),
        )
    }
}

@Composable
internal fun rememberPlayerProgressMotion(
    trackId: String,
    positionMs: Long,
    durationMs: Long,
    advancing: Boolean,
    switching: Boolean,
    lyricSeek: LyricProgressSeek? = null,
    active: Boolean = true,
): PlayerProgressMotionState {
    val authoritative = playerProgressFraction(positionMs, durationMs)
    val motion = remember { PlayerProgressMotionState(authoritative) }
    val scope = rememberCoroutineScope()
    val handoff = remember { PlayerProgressHandoff(trackId, active) }
    var handledLyricSeek by remember { mutableStateOf(lyricSeek?.revision) }
    val newLyricSeek = lyricSeek != null && lyricSeek.revision != handledLyricSeek && lyricSeek.trackId == trackId

    LaunchedEffect(trackId, lyricSeek, switching, active) {
        if (!active) { handledLyricSeek = lyricSeek?.revision; return@LaunchedEffect }
        if (switching || lyricSeek?.trackId != trackId) {
            handledLyricSeek = lyricSeek?.revision
            return@LaunchedEffect
        }
        if (!newLyricSeek) return@LaunchedEffect
        val request = lyricSeek
        val revision = motion.beginSeek(request.fraction)
        handledLyricSeek = request.revision
        // 音频已提交跳转，动画独立于周期进度回传，后续点击从当前帧续接。
        motion.animateSeek(revision)
    }

    LaunchedEffect(trackId, positionMs, durationMs, advancing, switching, active, motion.seekRevision, motion.stateRevision) {
        val previousTrackId = handoff.currentTrackId
        val action = handoff.update(trackId, switching, active)
        if (previousTrackId != trackId || action == PlayerProgressHandoffAction.RESET) motion.clearHold()
        if (action == PlayerProgressHandoffAction.SYNC) {
            // 常驻页恢复时直接对齐当前进度，不能把隐藏期间的换曲补播成归零动画。
            motion.snapTo(authoritative)
            if (!active) return@LaunchedEffect
        }
        // 跳转动画刚结束或拖动松手后先占住落点，缓冲期回传的旧位置不把进度条拉回去。
        if (motion.holding) return@LaunchedEffect
        if (motion.hasPendingSeek() || newLyricSeek) return@LaunchedEffect
        if (action == PlayerProgressHandoffAction.RESET) {
            // 自然过渡交接：下一首从中间切入，进度条平滑接到它的真实位置，不播放归零。
            // 目标取动画结束时 B 将到达的位置，接上后与随后的匀速推进无缝衔接。
            if (autoMixProgressHandoff(previousTrackId, trackId)) {
                motion.requestHandoff(scope, playerProgressFraction(positionMs + AUTOMIX_HANDOFF_MS, durationMs))
            } else motion.requestReset(scope)
        }
        if (switching) return@LaunchedEffect
        // 归零独立于采样任务存活；用户跳转会撤销它，后续更新不再补播归零。
        motion.awaitReset()
        if (motion.hasPendingSeek()) return@LaunchedEffect
        if (action == PlayerProgressHandoffAction.RETURN_TO_ORIGIN) {
            // 连点后回到原曲时，解除冻结并柔和追上仍在播放的真实位置。
            motion.alignTo(authoritative, 240)
        }

        if (!advancing) {
            motion.alignTo(authoritative, 120)
            return@LaunchedEffect
        }

        val driftMs = abs(motion.value - authoritative) * durationMs.coerceAtLeast(1L)
        if (driftMs > PROGRESS_DISCONTINUITY_MS) motion.snapTo(authoritative)
        val targetPosition = (positionMs + PROGRESS_SAMPLE_MS).coerceAtMost(durationMs.coerceAtLeast(0L))
        motion.advanceTo(
            playerProgressFraction(targetPosition, durationMs),
            (targetPosition - positionMs).coerceIn(1L, PROGRESS_SAMPLE_MS).toInt(),
        )
    }
    return motion
}

internal fun playerProgressFraction(positionMs: Long, durationMs: Long): Float =
    (positionMs.coerceAtLeast(0L).toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)

internal const val PROGRESS_SAMPLE_MS = 1_000L
private const val PROGRESS_DISCONTINUITY_MS = 2_000f
/** 交接动画时长：比跳转（240ms）稍长，读作“接过去”而不是“跳过去”。 */
private const val AUTOMIX_HANDOFF_MS = 480

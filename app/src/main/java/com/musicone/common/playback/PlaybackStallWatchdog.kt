package com.musicone

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * 输出卡住兜底：播放器报告正在播放、进度却连续几秒几乎不动时跳转一次（与用户拖进度条等效，清空整条输出链；
 * 自然过渡进行中则先中断过渡），并把输出端各层与过渡控制器的现场写进诊断日志。
 * 缓冲、暂停时播放器本就不算“正在播放”，不会误判；同一首最多自动跳转两次，换歌或重新装载后重新计次。
 * 跳转两次仍卡住，或想播放却长时间缓冲、一点数据都没读进来时，交给 [onStuck] 升级恢复（重新取源）。
 */
internal class PlaybackStallWatchdog(
    private val player: Player,
    private val onStuck: (mediaId: String, reason: String) -> Unit,
    private val handler: Handler = Handler(player.applicationLooper),
) : Player.Listener {
    private val detector = PlaybackStallDetector()
    private val buffering = PlaybackBufferingStallDetector()
    private val tick = object : Runnable {
        override fun run() {
            check()
            handler.postDelayed(this, CHECK_INTERVAL_MS)
        }
    }

    fun start() {
        player.addListener(this)
        handler.postDelayed(tick, CHECK_INTERVAL_MS)
    }

    fun release() {
        handler.removeCallbacks(tick)
        player.removeListener(this)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) = detector.rebase()

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) =
        detector.rebase()

    // 换歌或重新装载（含切走再切回同一首）都会换一个新条目，跳转次数重新计
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        detector.newMedia()
        buffering.reset()
    }

    private fun check() {
        val id = player.currentMediaItem?.mediaId
        checkBuffering(id)
        val stall = detector.observe(player.isPlaying, id, player.currentPosition,
            SystemClock.elapsedRealtime(), player.playbackParameters.speed) ?: return
        val title = player.currentMediaItem?.mediaMetadata?.title
        val automix = AutoMixSession.active.value != null
        val lastEnd = AutoMixSession.lastEnd.value?.second
        val controller = AutoMixEngine.controller
        // 现场：输出端各层状态与过渡控制器状态，定位卡在哪一层
        val scene = listOfNotNull(AutoMixEngine.sink?.diagnostics(), controller?.diagnostics(player)).joinToString("；")
        if (!stall.recover) {
            PlaybackDiagnosticsFile.append(TAG, "输出仍卡住，本首已自动跳转过 ${PlaybackStallDetector.MAX_RECOVERIES} 次，改为重新取源：" +
                "《$title》 进度 ${stall.positionMs}ms；$scene", android.util.Log.WARN)
            id?.let { onStuck(it, "跳转后输出仍卡住") }
            return
        }
        PlaybackDiagnosticsFile.append(TAG, "检测到输出卡住：《$title》 ${stall.elapsedMs}ms 内进度只走了 ${stall.advancedMs}ms，" +
            "停在 ${stall.positionMs}ms；过渡进行中=$automix 上次过渡结局=$lastEnd USB路由=${UsbAudioOutputStatus.current.value.route}；" +
            "$scene；第 ${stall.attempt} 次恢复", android.util.Log.WARN)
        // 过渡进行中：与用户拖进度条一样先中断过渡、只留当前歌曲再跳转
        if (controller?.recoverStall(player) == true) {
            PlaybackDiagnosticsFile.append(TAG, "已中断自然过渡并跳转恢复", android.util.Log.WARN)
            return
        }
        // 跳到与当前相同的毫秒位置播放器不会真正跳转（也就不会清空输出链），偏开 1ms
        val position = player.currentPosition
        player.seekTo(if (position > 0L) position - 1L else position + 1L)
    }

    private fun checkBuffering(id: String?) {
        val waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        val stuck = buffering.observe(waiting, id, player.bufferedPosition, SystemClock.elapsedRealtime()) ?: return
        val title = player.currentMediaItem?.mediaMetadata?.title
        PlaybackDiagnosticsFile.append(TAG, "检测到缓冲卡住：《$title》 缓冲 ${stuck.elapsedMs}ms 没读进新数据，" +
            "进度 ${player.currentPosition}ms 已缓冲到 ${stuck.bufferedPositionMs}ms；" +
            "USB路由=${UsbAudioOutputStatus.current.value.route}，改为重新取源", android.util.Log.WARN)
        id?.let { onStuck(it, "缓冲读不进数据") }
    }

    private companion object {
        const val TAG = "MusicOneStall"
        const val CHECK_INTERVAL_MS = 1_000L
    }
}

/** 一次缓冲卡住判定：等了多久、已缓冲位置停在哪。 */
internal data class PlaybackBufferingStall(val elapsedMs: Long, val bufferedPositionMs: Long)

/**
 * 缓冲卡住判定（纯逻辑，便于单测）：想播放且处于缓冲中，已缓冲位置连续 [STALL_MS] 一点没往前走才算卡住；
 * 只要读进了数据就重新起算，网速慢但还在读不会误判。同一段缓冲只报一次。
 * 时长取 HTTP 读超时（8 秒）再加一次重连的余量：真断流时比 Media3 自己几轮超时重试后报错要早。
 */
internal class PlaybackBufferingStallDetector {
    private var since = -1L
    private var mediaId: String? = null
    private var bufferedMs = 0L
    private var reported = false

    fun reset() { since = -1L; reported = false }

    fun observe(waiting: Boolean, id: String?, bufferedPositionMs: Long, nowMs: Long): PlaybackBufferingStall? {
        if (!waiting) { reset(); return null }
        if (since < 0L || id != mediaId || bufferedPositionMs != bufferedMs) {
            since = nowMs
            mediaId = id
            bufferedMs = bufferedPositionMs
            reported = false
            return null
        }
        val elapsed = nowMs - since
        if (reported || elapsed < STALL_MS) return null
        reported = true
        return PlaybackBufferingStall(elapsed, bufferedPositionMs)
    }

    companion object {
        const val STALL_MS = 12_000L
    }
}

/** 一次卡住判定：recover 为假表示本首自动跳转次数已用完，改为升级恢复。 */
internal data class PlaybackStall(
    val positionMs: Long,
    val advancedMs: Long,
    val elapsedMs: Long,
    val attempt: Int,
    val recover: Boolean,
)

/** 卡住判定（纯逻辑，便于单测）：在播放状态下，一个观察窗口内进度不足应走时长的两成即算卡住。 */
internal class PlaybackStallDetector {
    private var hasBase = false
    private var baseId: String? = null
    private var basePositionMs = 0L
    private var baseAtMs = 0L
    private var recoveredId: String? = null
    private var recoveries = 0
    private var exhaustedReported = false

    fun rebase() { hasBase = false }

    /** 换了新条目：重新观察，跳转次数也重新计。 */
    fun newMedia() {
        hasBase = false
        recoveredId = null
        recoveries = 0
        exhaustedReported = false
    }

    fun observe(playing: Boolean, mediaId: String?, positionMs: Long, nowMs: Long, speed: Float): PlaybackStall? {
        if (!playing) { hasBase = false; return null }
        if (!hasBase || mediaId != baseId) {
            setBase(mediaId, positionMs, nowMs)
            return null
        }
        val elapsed = nowMs - baseAtMs
        if (elapsed < STALL_WINDOW_MS) return null
        val advanced = positionMs - basePositionMs
        if (advanced >= elapsed * speed.coerceAtLeast(0.1f) * MIN_PROGRESS_RATIO) {
            setBase(mediaId, positionMs, nowMs)
            return null
        }
        if (mediaId != recoveredId) { recoveredId = mediaId; recoveries = 0; exhaustedReported = false }
        // 跳转后从新位置重新观察
        hasBase = false
        if (recoveries >= MAX_RECOVERIES) {
            // 次数用完只报一次，避免每个窗口都记一条
            if (exhaustedReported) return null
            exhaustedReported = true
            return PlaybackStall(positionMs, advanced, elapsed, recoveries, recover = false)
        }
        recoveries++
        return PlaybackStall(positionMs, advanced, elapsed, recoveries, recover = true)
    }

    private fun setBase(mediaId: String?, positionMs: Long, nowMs: Long) {
        hasBase = true
        baseId = mediaId
        basePositionMs = positionMs
        baseAtMs = nowMs
    }

    companion object {
        const val STALL_WINDOW_MS = 3_000L
        const val MIN_PROGRESS_RATIO = 0.2f
        const val MAX_RECOVERIES = 2
    }
}

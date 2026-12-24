package com.musicone.stats

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.musicone.AudioQuality
import com.musicone.MusicTrack
import com.musicone.UsbAudioOutputRoute
import com.musicone.UsbAudioOutputStatus
import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import com.musicone.source.sdk.SourcePlaybackSessionEvent
import com.musicone.source.sdk.SourcePlaybackSessionEventType
import com.musicone.source.sdk.SourcePlaybackSessionObserver
import com.musicone.sourceintegration.SourcePlaybackSessionReporter
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 给本机听歌统计计时：复用音源上报用的会话计时器，另开一份专门写本机记录，两边互不影响。
 * 播放器线程只负责转发调用，写库在单独的后台线程按顺序执行。
 */
internal class ListeningRecorder(context: Context, private val quality: () -> AudioQuality?) {
    private val app = context.applicationContext
    private val store by lazy { ListeningStore.get(app) }
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "ListeningRecorder").apply { isDaemon = true } }
    @Volatile private var nextAutoMix = false

    /** 会话开始时取一次输出状态，之后整段会话沿用。 */
    private inner class Recording(val start: ListeningStart) : SourcePlaybackSessionObserver {
        var lastWrite = 0L
        var counted = false
        override suspend fun onPlaybackSession(event: SourcePlaybackSessionEvent) = handle(event)
        fun handle(event: SourcePlaybackSessionEvent) {
            when (event.type) {
                SourcePlaybackSessionEventType.START -> store.start(start.copy(sessionId = event.sessionId, startedAt = event.occurredAtMs))
                SourcePlaybackSessionEventType.END -> store.progress(event.sessionId, event.playedMs, true, event.endReason?.name)
                else -> {
                    // 每秒都有进度，写库放宽到 10 秒一次；刚跨过 65% 时立即写，计数不等下一轮。
                    val crossing = !counted && listeningCounts(event.playedMs, start.durationMs)
                    if (event.type == SourcePlaybackSessionEventType.PROGRESS && !crossing && event.playedMs - lastWrite < 10_000) return
                    store.progress(event.sessionId, event.playedMs, false, null)
                }
            }
            lastWrite = event.playedMs
            if (listeningCounts(event.playedMs, start.durationMs)) counted = true
        }
    }

    private val timer = SourcePlaybackSessionReporter(
        observerFor = { track -> if (ListeningPreferences.paused(app)) null else Recording(startOf(track)) },
        elapsed = SystemClock::elapsedRealtime,
        wallTime = System::currentTimeMillis,
        newId = { UUID.randomUUID().toString() },
        dispatch = { observer, event ->
            writer.execute {
                try { (observer as Recording).handle(event()) }
                catch (failure: Exception) { Log.w("ListeningRecorder", "写入听歌记录失败：${failure.javaClass.simpleName}") }
            }
        },
        closeDispatch = { writer.shutdown() },
    )

    private fun startOf(track: MusicTrack): ListeningStart {
        val active = quality()?.capabilityQuality
        val route = UsbAudioOutputStatus.current.value.route
        val autoMix = nextAutoMix.also { nextAutoMix = false }
        return ListeningStart("", 0, track.source.id, track.id, track.title, track.artists, track.album,
            track.durationMs.coerceAtLeast(0), active?.name,
            lossless = active == AudioQuality.LOSSLESS || active == AudioQuality.HI_RES,
            hiRes = active == AudioQuality.HI_RES,
            usb = route == UsbAudioOutputRoute.SYSTEM_BIT_PERFECT || route == UsbAudioOutputRoute.DIRECT_UAC2,
            autoMix = autoMix, artworkUrl = track.artworkUrl.orEmpty(), artistList = track.listeningArtists(),
            albumId = track.albumId, albumRef = track.albumReference)
    }

    fun observe(track: MusicTrack, advancing: Boolean, positionMs: Long, completed: Boolean = false, progress: Boolean = false) =
        timer.observe(track, advancing, positionMs, completed, progress)
    fun pause(positionMs: Long) = timer.pause(positionMs)
    fun prepare(track: MusicTrack, positionMs: Long, continuing: Boolean) = timer.prepare(track, positionMs, continuing)
    fun finish(reason: SourcePlaybackSessionEndReason, positionMs: Long? = null) = timer.finish(reason, positionMs)
    fun close(positionMs: Long) = timer.close(positionMs)
    /** 自然过渡接上的下一首，开始计时时记一笔。 */
    fun markAutoMix() { nextAutoMix = true }
}

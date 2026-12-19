package com.musicone

import android.content.Context
import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import com.musicone.sourceintegration.SourcePlaybackSessionReporter
import com.musicone.stats.ListeningRecorder

/** 播放会话计时的统一入口：音源上报和本机听歌统计各自计时，播放器只调这一处。 */
internal class PlaybackSessionTimers(context: Context, quality: () -> AudioQuality?) {
    private val source = SourcePlaybackSessionReporter(context)
    private val listening = ListeningRecorder(context, quality)

    fun observe(track: MusicTrack, advancing: Boolean, positionMs: Long, completed: Boolean = false, progress: Boolean = false) {
        source.observe(track, advancing, positionMs, completed, progress)
        listening.observe(track, advancing, positionMs, completed, progress)
    }
    fun pause(positionMs: Long) { source.pause(positionMs); listening.pause(positionMs) }
    fun prepare(track: MusicTrack, positionMs: Long, continuing: Boolean) {
        source.prepare(track, positionMs, continuing); listening.prepare(track, positionMs, continuing)
    }
    fun finish(reason: SourcePlaybackSessionEndReason, positionMs: Long? = null) {
        source.finish(reason, positionMs); listening.finish(reason, positionMs)
    }
    fun close(positionMs: Long) { source.close(positionMs); listening.close(positionMs) }
    fun markAutoMix() = listening.markAutoMix()
}

package com.musicone.source.netease

import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import com.musicone.source.sdk.SourcePlaybackSessionEvent
import com.musicone.source.sdk.SourcePlaybackSessionEventType
import com.musicone.source.sdk.SourcePlaybackSessionObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 网易云真实收听上报：开始播放时发 startplay 让歌曲进入服务端「最近播放」，
 * 会话结束时发 play（带本会话实际收听秒数）让「听歌排行」和听歌时长计入。
 * 报文走 clientlog.music.163.com 的 eapi 通道；发到 music.163.com 的 weapi 打卡会被静默丢弃。
 * 上报只是尽力而为：失败不影响播放，也不重发已经结算过的时长。
 */
internal class NeteaseListenReporter(
    private val session: NeteaseSession,
    private val recent: NeteaseRecentStore,
    private val recentPlaylists: NeteaseRecentPlaylistStore,
) : SourcePlaybackSessionObserver {

    /** 单个播放会话：sequence 去重，playedMs 始终取已处理过的最大累计值。 */
    private class Active(
        val sessionId: String,
        val trackId: String,
        val accountId: String,
        val playlist: JSONObject?,
        var sequence: Long,
        var playedMs: Long,
        var playlistRecorded: Boolean = false,
    )

    @Volatile private var active: Active? = null

    override suspend fun onPlaybackSession(event: SourcePlaybackSessionEvent) = withContext(Dispatchers.IO) {
        if (event.track.track.identity.sourceId != NETEASE_SOURCE_ID) return@withContext
        if (event.type == SourcePlaybackSessionEventType.START) {
            begin(event)
            return@withContext
        }
        val current = active?.takeIf { it.sessionId == event.sessionId } ?: return@withContext
        if (event.sequence <= current.sequence) return@withContext
        current.sequence = event.sequence
        if (event.playedMs > current.playedMs) current.playedMs = event.playedMs
        recordPlaylist(current)
        if (event.type == SourcePlaybackSessionEventType.END) finish(event, current)
    }

    /** 真正播出声音后才记歌单，每个会话只记一次；写入失败不影响播放。 */
    private fun recordPlaylist(current: Active) {
        val playlist = current.playlist ?: return
        if (current.playlistRecorded || current.playedMs <= 0) return
        current.playlistRecorded = true
        runCatching { recentPlaylists.record(current.accountId, playlist, System.currentTimeMillis()) }
    }

    private suspend fun begin(event: SourcePlaybackSessionEvent) {
        if (active?.sessionId == event.sessionId) return
        active = null
        val account = session.account ?: return
        val credential = session.credential()
        if (credential.isBlank()) return
        // 换号前开始的旧会话不属于当前账号，直接丢弃。
        val owner = event.track.track.identity.accountId
        if (!owner.isNullOrBlank() && owner != account.userId) return
        val trackId = event.track.track.identity.remoteId
        if (trackId.isBlank() || trackId.any { !it.isDigit() }) return
        val playlist = event.track.playlistOrigin()
        active = Active(event.sessionId, trackId, account.userId, playlist, event.sequence, event.playedMs)
        try {
            session.api.scrobbleStart(credential, trackId, playlist?.optLong("id") ?: 0L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 上报失败不影响播放
        }
    }

    private suspend fun finish(event: SourcePlaybackSessionEvent, current: Active) {
        try {
            if (current.playedMs > 0) runCatching { recent.record(event.track.toNetease()) }
            val credential = session.credential()
            val seconds = current.playedMs / 1000
            if (seconds <= 0 || credential.isBlank() || session.account?.userId != current.accountId) return
            session.api.scrobblePlay(credential, current.trackId, seconds, neteaseScrobbleEnd(event.endReason),
                current.playlist?.optLong("id") ?: 0L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 上报失败不影响播放，也不重发这一段时长
        } finally {
            active = null
        }
    }
}

/** 对齐官方客户端的 play 日志：自然播完、用户切歌、异常中断分别用不同的 end 值。 */
internal fun neteaseScrobbleEnd(reason: SourcePlaybackSessionEndReason?): String = when (reason) {
    SourcePlaybackSessionEndReason.COMPLETED -> "playend"
    SourcePlaybackSessionEndReason.SWITCHED, SourcePlaybackSessionEndReason.STOPPED -> "ui"
    SourcePlaybackSessionEndReason.ERROR -> "exception"
    SourcePlaybackSessionEndReason.RELEASED, null -> "interrupt"
}

/** startplay 日志体；content 写来源歌单 id，不是从歌单播放时为 0。 */
internal fun neteaseStartPlayBody(trackId: Long, playlistId: Long = 0L): JSONObject = JSONObject()
    .put("id", trackId).put("type", "song").put("mainsite", "1").put("mainsiteWeb", "1")
    .put("content", "id=$playlistId")

/** play 日志体；time 是本会话实际收听秒数，source/sourceId 是来源歌单。 */
internal fun neteasePlayBody(trackId: Long, seconds: Long, end: String, playlistId: Long = 0L): JSONObject = JSONObject()
    .put("download", 0).put("end", end).put("id", trackId).put("sourceId", playlistId)
    .put("time", seconds.coerceAtLeast(0)).put("type", "song").put("wifi", 0)
    .put("source", "list").put("mainsite", "1").put("mainsiteWeb", "1")
    .put("content", "id=$playlistId")

/** 把单条日志包成 feedback/weblog 认识的 logs 数组字符串。 */
internal fun neteaseScrobblePayload(action: String, body: JSONObject): String = JSONObject()
    .put("logs", JSONArray().put(JSONObject().put("action", action).put("json", body)).toString())
    .toString()


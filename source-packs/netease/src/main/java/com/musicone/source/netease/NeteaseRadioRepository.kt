package com.musicone.source.netease

import android.util.Log
import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** “猜你喜欢”电台：按设置播放心动模式接私人 FM，或只播放私人 FM。 */
internal class NeteaseRadioRepository(private val session: NeteaseSession, private val preferences: NeteaseRadioPreferences) {
    private class RadioSession(val id: Long, val revision: Long, val queue: NeteaseRadioQueue)

    private val algs = ConcurrentHashMap<String, String>()
    private val ids = AtomicLong(System.currentTimeMillis())
    @Volatile private var current: RadioSession? = null
    @Volatile private var liked: NeteaseLikedSongs? = null

    suspend fun next(previous: SourcePayload?): SourceRadioBatch = withContext(Dispatchers.IO) {
        requireCookie()
        val position = previous?.takeIf { it.format == PAYLOAD_FORMAT }
            ?.let { runCatching { JSONObject(it.encoded) }.getOrNull() }
        val resumed = current?.takeIf {
            position != null && it.id == position.optLong("session") && it.revision == session.revision.get()
        }
        val radio = resumed ?: RadioSession(ids.incrementAndGet(), session.revision.get(), newQueue()).also { current = it }
        val offset = if (resumed == null) 0 else position?.optInt("offset")?.coerceAtLeast(0) ?: 0
        val tracks = radio.queue.window(offset, preferences.heartFirst)
        tracks.forEach { item -> if (item.alg.isNotBlank()) algs[item.track.id] = item.alg }
        SourceRadioBatch(tracks.map { it.track.toDetails(session.account?.userId) },
            SourcePayload(PAYLOAD_FORMAT, 1, JSONObject().put("session", radio.id)
                .put("offset", if (tracks.isEmpty()) offset else offset + 1).toString()))
    }

    suspend fun trash(track: SourceTrackDetails) = withContext(Dispatchers.IO) {
        session.api.trashFmTrack(requireCookie(), track.track.identity.remoteId, algs[track.stableId].orEmpty())
    }

    private fun newQueue() = NeteaseRadioQueue(
        loadHeart = ::heartTracks,
        loadFm = { session.api.personalFm(requireCookie()).parseFmTracks(hasVipAccess()) },
        heartFailed = { Log.w("NeteaseRadio", "心动模式加载失败，改用私人 FM：${it.message}") },
    )

    /** 没有起点时从红心歌里随机挑一首，让每次打开的内容不一样；没有红心歌就没有心动模式。 */
    private fun heartTracks(seedId: String?): List<NeteaseFmTrack> {
        val cookie = requireCookie()
        val userId = session.account?.userId.orEmpty()
        val songs = liked?.takeIf { it.userId == userId } ?: session.api.likedSongs(cookie, userId).also { liked = it }
        val seed = seedId ?: songs.songIds.randomOrNull() ?: run {
            liked = null
            return emptyList()
        }
        return session.api.heartMode(cookie, seed, songs.playlistId).parseHeartTracks(hasVipAccess())
    }

    private fun hasVipAccess() = session.account?.hasVipAccess == true

    private fun requireCookie(): String = session.credential()
        .ifBlank { throw NeteaseApiException("请先登录网易云音乐", 301) }

    private companion object { const val PAYLOAD_FORMAT = "netease.radio.queue" }
}

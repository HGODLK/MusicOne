package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** 私人 FM：按网易云返回顺序出歌，跳过与上一批重复的曲目。 */
internal class NeteaseRadioRepository(private val session: NeteaseSession) {
    private val algs = ConcurrentHashMap<String, String>()

    suspend fun next(previous: SourcePayload?): SourceRadioBatch = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val account = session.account
        val previousIds = if (previous?.format == "netease.radio" && previous.encoded.isNotBlank()) {
            runCatching { JSONObject(previous.encoded).optJSONArray("ids") }.getOrNull()
                ?.let { array -> (0 until array.length()).map(array::optString) }.orEmpty()
        } else emptyList()
        val values = session.api.personalFm(cookie).parseFmTracks(account?.hasVipAccess == true)
        val selected = values.filter { it.track.id !in previousIds }
        selected.forEach { item -> if (item.alg.isNotBlank()) algs[item.track.id] = item.alg }
        SourceRadioBatch(selected.map { it.track.toDetails(account?.userId) },
            SourcePayload("netease.radio", 1, JSONObject().put("ids", JSONArray(previousIds + selected.map { it.track.id })).toString()))
    }

    suspend fun trash(track: SourceTrackDetails) = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        session.api.trashFmTrack(cookie, track.track.identity.remoteId, algs[track.stableId].orEmpty())
    }
}
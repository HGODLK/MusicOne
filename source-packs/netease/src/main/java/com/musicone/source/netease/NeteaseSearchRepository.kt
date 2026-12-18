package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 搜索：歌曲 / 歌单 / 歌手 / 专辑与搜索建议。 */
internal class NeteaseSearchRepository(private val session: NeteaseSession) {
    suspend fun search(query: String, kind: SourceSearchKind, request: SourceCursorRequest): SourceSearchResult = withContext(Dispatchers.IO) {
        val normalized = query.trim()
        if (normalized.isBlank()) return@withContext SourceSearchResult()
        val cookie = session.credential()
        val account = session.account
        val owner = account?.userId
        val vip = account?.hasVipAccess == true
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 100)
        val type = when (kind) {
            SourceSearchKind.TRACK -> 1
            SourceSearchKind.ALBUM -> 10
            SourceSearchKind.ARTIST -> 100
            SourceSearchKind.COLLECTION -> 1000
            else -> throw UnsupportedOperationException("网易云不支持此搜索类型")
        }
        val response = session.api.cloudSearch(normalized, cookie, type, offset, limit)
        val result = response.optJSONObject("result") ?: JSONObject()
        val total = when (kind) {
            SourceSearchKind.TRACK -> result.optInt("songCount")
            SourceSearchKind.ALBUM -> result.optInt("albumCount")
            SourceSearchKind.ARTIST -> result.optInt("artistCount")
            else -> result.optInt("playlistCount")
        }
        val next = (offset + limit).takeIf { total > it }?.toString()
        when (kind) {
            SourceSearchKind.TRACK -> SourceSearchResult(tracks = searchTracks(response, vip, cookie).map { it.toDetails(owner) }, nextCursor = next)
            SourceSearchKind.COLLECTION -> SourceSearchResult(collections = response.parseSearchPlaylists(owner.orEmpty()).map { it.toCollection(owner) }, nextCursor = next)
            SourceSearchKind.ARTIST -> SourceSearchResult(entities = response.parseSearchArtists().map { it.toEntity() }, nextCursor = next)
            SourceSearchKind.ALBUM -> SourceSearchResult(collections = response.parseSearchAlbums().map { it.toCollection(owner) }, nextCursor = next)
            else -> SourceSearchResult()
        }
    }

    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        session.api.searchSuggestions(query, session.credential())
    }

    /** 搜索结果的歌曲可能不带播放权限，按需补齐一次歌曲详情。 */
    private fun searchTracks(response: JSONObject, vip: Boolean, cookie: String): List<NeteaseTrack> {
        val tracks = response.parseSearchTracks(vip)
        val missing = response.optJSONObject("result")?.optJSONArray("songs")?.let { songs ->
            (0 until songs.length()).mapNotNull { index ->
                songs.optJSONObject(index)?.takeIf { it.optJSONObject("privilege") == null }
                    ?.optLong("id")?.takeIf { it > 0L }?.toString()
            }
        }.orEmpty()
        if (missing.isEmpty()) return tracks
        val details = runCatchingCancellable { session.api.songDetails(missing, cookie, vip).associateBy { it.id } }.getOrNull() ?: return tracks
        return tracks.map { details[it.id] ?: it }
    }
}
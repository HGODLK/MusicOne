package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 歌手与专辑实体。 */
internal class NeteaseEntityRepository(private val session: NeteaseSession) {
    suspend fun entity(reference: SourceEntityRef): SourceEntity = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        when (reference.kind) {
            "artist" -> {
                val profile = session.api.artistDetail(reference.id, cookie).parseArtistProfile()
                SourceEntity(reference, profile.description, SourceArtwork(profile.picUrl), mapOf(
                    "trackCount" to profile.trackCount.toString(),
                    "collectionCount" to profile.albumCount.toString(),
                    "albumCount" to profile.albumCount.toString(),
                    "sortOptions" to "popular,latest",
                    "artworkUrl" to profile.picUrl.orEmpty(),
                ))
            }
            "album" -> {
                val (hit, _) = session.api.albumDetail(reference.id, cookie).parseAlbumDetail(session.account?.hasVipAccess == true)
                SourceEntity(reference, hit.description, SourceArtwork(hit.picUrl), mapOf(
                    "trackCount" to hit.count.toString(),
                    "artist" to hit.artistName,
                    "artworkUrl" to hit.picUrl.orEmpty(),
                ))
            }
            else -> throw UnsupportedOperationException("网易云不支持此实体")
        }
    }

    suspend fun artwork(reference: SourceEntityRef): SourceArtwork = withContext(Dispatchers.IO) {
        val cached = runCatching { JSONObject(reference.payload.encoded).optString("artworkUrl") }.getOrNull()
        if (!cached.isNullOrBlank()) SourceArtwork(cached.asNeteaseHttpsUrl())
        else entity(reference).artwork
    }

    suspend fun tracks(reference: SourceEntityRef, request: SourceCursorRequest): SourcePage<SourceTrackDetails> =
        when (reference.kind) {
            "album" -> albumTracks(reference.id, request)
            "artist" -> {
                val sort = runCatching { JSONObject(reference.payload.encoded).optString("sort") }.getOrDefault("popular")
                artistSongs(reference.id, sort, request)
            }
            else -> throw UnsupportedOperationException("网易云不支持此实体的歌曲列表")
        }

    suspend fun albumTracks(albumId: String, request: SourceCursorRequest): SourcePage<SourceTrackDetails> = withContext(Dispatchers.IO) {
        val account = session.account
        val (_, songs) = session.api.albumDetail(albumId, session.credential()).parseAlbumDetail(account?.hasVipAccess == true)
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 100)
        val selected = songs.drop(offset).take(limit)
        SourcePage(selected.map { it.toDetails(account?.userId) }, (offset + selected.size).takeIf { it < songs.size }?.toString())
    }

    suspend fun artistSongs(id: String, sort: String, request: SourceCursorRequest): SourcePage<SourceTrackDetails> = withContext(Dispatchers.IO) {
        val account = session.account
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 100)
        val order = if (sort == "latest") "time" else "hot"
        val response = session.api.artistSongs(id, session.credential(), order, offset, limit)
        val songs = response.parseArtistSongs(account?.hasVipAccess == true)
        val more = response.optBoolean("more", false)
        val next = (offset + songs.size).takeIf { more && songs.isNotEmpty() }?.toString()
        SourcePage(songs.map { it.toDetails(account?.userId) }, next)
    }

    /** 歌手内搜索：云搜索后只保留属于该歌手的歌曲。 */
    suspend fun searchArtistSongs(
        reference: SourceEntityRef,
        query: String,
        request: SourceCursorRequest,
    ): SourcePage<SourceTrackDetails> = withContext(Dispatchers.IO) {
        val normalized = query.trim()
        if (normalized.isBlank()) return@withContext SourcePage(emptyList(), null)
        val account = session.account
        val vip = account?.hasVipAccess == true
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 50)
        val rawLimit = (limit * 3).coerceIn(limit, 100)
        val response = session.api.cloudSearch("${reference.name} $normalized".trim(), session.credential(), 1, offset, rawLimit)
        val songs = response.parseSearchTracks(vip).filter { track ->
            track.artistRefs.any { it.id == reference.id } || track.artists.contains(reference.name, ignoreCase = true)
        }
        val total = response.optJSONObject("result")?.optInt("songCount") ?: 0
        val nextOffset = offset + rawLimit
        SourcePage(songs.take(limit).map { it.toDetails(account?.userId) },
            nextOffset.takeIf { total > nextOffset }?.toString())
    }

    suspend fun collections(reference: SourceEntityRef, request: SourceCursorRequest): SourcePage<SourceCollection> = withContext(Dispatchers.IO) {
        require(reference.kind == "artist") { "只有歌手提供专辑列表" }
        val owner = session.account?.userId
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 100)
        val response = session.api.artistAlbums(reference.id, session.credential(), offset, limit)
        val albums = response.parseArtistAlbums()
        val more = response.optBoolean("more", false)
        val next = (offset + albums.size).takeIf { more && albums.isNotEmpty() }?.toString()
        SourcePage(albums.map { it.toCollection(owner) }, next)
    }
}
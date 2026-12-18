package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 资料库分区、歌单详情与歌曲分页。 */
internal class NeteaseLibraryRepository(private val session: NeteaseSession) {
    suspend fun library(section: SourceLibrarySection, request: SourceCursorRequest): SourcePage<SourceCollection> = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        val account = session.account
        val owner = account?.userId
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = request.limit.coerceIn(1, 100)
        if (section == SourceLibrarySection.SAVED_ALBUMS) {
            if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
            val albums = session.api.subscribedAlbums(cookie, offset, limit).parseSubscribedAlbums()
            val next = (offset + albums.size).takeIf { albums.isNotEmpty() && albums.size >= limit }?.toString()
            return@withContext SourcePage(albums.map { it.toCollection(owner) }, next)
        }
        val playlists = session.api.userPlaylists(cookie, owner.orEmpty())
        val values = playlists.filter { playlist ->
            when (section) {
                SourceLibrarySection.CREATED_COLLECTIONS -> playlist.isOwned && !playlist.isPlatformFavorites
                SourceLibrarySection.SAVED_COLLECTIONS -> !playlist.isOwned && !playlist.isPlatformFavorites
                SourceLibrarySection.FAVORITE_TRACKS -> playlist.isPlatformFavorites
                else -> false
            }
        }
        val selected = values.drop(offset).take(limit)
        SourcePage(selected.map { it.toCollection(owner) }, (offset + selected.size).takeIf { it < values.size }?.toString())
    }

    suspend fun detail(collection: SourceCollection): SourceCollection = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        val owner = session.account?.userId
        val albumId = neteaseAlbumId(collection)
        if (albumId != null) {
            val (hit, _) = session.api.albumDetail(albumId, cookie).parseAlbumDetail(session.account?.hasVipAccess == true)
            return@withContext hit.toCollection(owner).copy(stableId = collection.stableId, identity = collection.identity)
        }
        session.api.playlistPage(collection.toNetease(), cookie, session.account?.hasVipAccess == true, null)
            .playlist.toCollection(owner)
    }

    suspend fun tracks(collection: SourceCollection, request: SourceCursorRequest): SourcePage<SourceTrackDetails> = withContext(Dispatchers.IO) {
        val cookie = session.credential()
        val account = session.account
        val owner = account?.userId
        val vip = account?.hasVipAccess == true
        val limit = request.limit.coerceIn(1, 100)
        val offset = request.cursor?.let { cursor -> runCatching { JSONObject(cursor).optInt("offset", -1) }.getOrNull() }
            ?.takeIf { it >= 0 } ?: request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val albumId = neteaseAlbumId(collection)
        if (albumId != null) {
            val (_, songs) = session.api.albumDetail(albumId, cookie).parseAlbumDetail(vip)
            val selected = songs.drop(offset).take(limit)
            return@withContext SourcePage(selected.map { it.toDetails(owner) }, (offset + selected.size).takeIf { it < songs.size }?.toString())
        }
        val sort = session.collectionSort.selected(collection, owner)
        if (sort == null || sort == "ADDED_DESC") {
            val cursor = request.cursor?.let { encoded -> runCatching {
                JSONObject(encoded).let { value ->
                    val ids = value.optJSONArray("ids")
                    NeteaseTrackCursor(value.optInt("offset", 0), ids?.let { array -> (0 until array.length()).map(array::getString) })
                }
            }.getOrNull() }
            val page = session.api.playlistPage(collection.toNetease(), cookie, vip, cursor)
            val next = page.next?.let { JSONObject().put("offset", it.offset).put("ids", JSONArray(it.trackIds ?: emptyList<String>())).toString() }
            return@withContext SourcePage(page.playlist.tracks.map { it.toDetails(owner) }, next)
        }
        // 名称或加入时间排序需要完整列表，先按服务端顺序拉完再排序分页
        val full = collectPlaylistTrackPages { cursor -> session.api.playlistPage(collection.toNetease(), cookie, vip, cursor) }
        val sorted = sortedNeteaseCollection(full.tracks, sort) { it.title }
        val selected = sorted.drop(offset).take(limit)
        SourcePage(selected.map { it.toDetails(owner) }, (offset + selected.size).takeIf { it < sorted.size }?.toString())
    }
}
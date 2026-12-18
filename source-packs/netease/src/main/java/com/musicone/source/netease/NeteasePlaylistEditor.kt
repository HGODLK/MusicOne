package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 歌单创建 / 编辑 / 删除 / 增删歌曲，以及“添加到歌单”所需的本地归属索引。 */
internal class NeteasePlaylistEditor(private val context: Context, private val session: NeteaseSession) {
    private val preferences = context.getSharedPreferences("netease_collection_membership", Context.MODE_PRIVATE)

    private fun requireCookie(): String = session.credential().takeIf(String::isNotBlank)
        ?: throw NeteaseApiException("请先登录网易云音乐", 301)

    private fun requireOwner(): String = session.account?.userId?.takeIf(String::isNotBlank)
        ?: throw NeteaseApiException("请先登录网易云音乐", 301)

    private fun ownedPlaylist(collection: SourceCollection, playlists: List<NeteasePlaylist>): NeteasePlaylist {
        require(neteaseAlbumId(collection) == null) { "专辑不支持此操作" }
        return playlists.firstOrNull { it.remoteId() == collection.identity.remoteId && it.isOwned && !it.isPlatformFavorites }
            ?: error("只能修改当前账号自建歌单")
    }

    suspend fun writableCollections(): List<SourceCollection> = withContext(Dispatchers.IO) {
        val owner = requireOwner()
        val values = session.api.userPlaylists(requireCookie(), owner).filter { it.isOwned && !it.isPlatformFavorites }
        val collections = values.map { it.toCollection(owner) }
        saveTargets(owner, collections)
        collections
    }

    suspend fun cachedWritableCollections(): List<SourceCollection>? = withContext(Dispatchers.IO) {
        val owner = session.account?.userId?.takeIf(String::isNotBlank) ?: return@withContext null
        readTargets(owner)
    }

    suspend fun create(edit: SourceCollectionEdit): SourceCollection = withContext(Dispatchers.IO) {
        require(edit.title.isNotBlank()) { "请输入歌单名称" }
        require(edit.artworkUri == null) { "网易云现有协议不支持手动上传歌单封面" }
        require(edit.description.isBlank()) { "网易云创建歌单暂不支持同时设置简介" }
        val cookie = requireCookie()
        val owner = requireOwner()
        val body = session.api.createPlaylist(cookie, edit.title.trim())
        val createdId = body.optLong("id").takeIf { it > 0 }?.toString()
            ?: body.optJSONObject("playlist")?.optLong("id")?.takeIf { it > 0 }?.toString()
            ?: throw SourceOperationException("created-refresh-required", "歌单已创建，请刷新列表确认", true)
        val created = session.api.userPlaylists(cookie, owner).firstOrNull { it.remoteId() == createdId }
            ?: shellPlaylist(createdId, edit.title.trim(), cookie)
        created.toCollection(owner).also { invalidateMembers(owner, createdId) }
    }

    suspend fun edit(collection: SourceCollection, edit: SourceCollectionEdit): SourceCollection = withContext(Dispatchers.IO) {
        require(edit.title.isNotBlank()) { "请输入歌单名称" }
        require(edit.artworkUri == null) { "网易云现有协议不支持手动上传歌单封面" }
        val cookie = requireCookie()
        val owner = requireOwner()
        val target = ownedPlaylist(collection, session.api.userPlaylists(cookie, owner))
        // 宿主只传标题时保留原简介，避免把歌单简介清空
        val description = edit.description.ifBlank { target.description }
        session.api.updatePlaylist(cookie, target.remoteId(), edit.title.trim(), description)
        target.copy(title = edit.title.trim(), description = description).toCollection(owner)
    }

    suspend fun delete(collection: SourceCollection) = withContext(Dispatchers.IO) {
        val cookie = requireCookie()
        val owner = requireOwner()
        val target = ownedPlaylist(collection, session.api.userPlaylists(cookie, owner))
        session.api.deletePlaylist(cookie, target.remoteId())
        invalidateMembers(owner, target.remoteId())
        Unit
    }

    suspend fun changeTracks(collection: SourceCollection, tracks: List<SourceTrackDetails>, add: Boolean) = withContext(Dispatchers.IO) {
        val cookie = requireCookie()
        val owner = requireOwner()
        val target = ownedPlaylist(collection, session.api.userPlaylists(cookie, owner))
        val ids = tracks.map { it.track.identity.remoteId }.filter(String::isNotBlank).distinct()
        for (id in ids) session.api.changePlaylistTrack(cookie, target.remoteId(), id, add)
        updateMembers(owner, target.remoteId(), ids.map { "netease-$it" }, add)
    }

    suspend fun containedTracks(collection: SourceCollection, tracks: List<SourceTrackDetails>, policy: SourceFetchPolicy): Set<String>? =
        withContext(Dispatchers.IO) {
            if (neteaseAlbumId(collection) != null) return@withContext emptySet()
            val owner = session.account?.userId?.takeIf(String::isNotBlank) ?: return@withContext null
            val wanted = tracks.filter { it.track.identity.sourceId == NETEASE_SOURCE_ID }.mapTo(linkedSetOf()) { it.stableId }
            if (policy == SourceFetchPolicy.CACHE_FIRST) {
                val cached = readMembers(owner, collection.identity.remoteId) ?: return@withContext null
                return@withContext wanted intersect cached
            }
            val cookie = session.credential()
            if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
            val members = session.api.playlistTrackIds(collection.identity.remoteId, cookie)
            writeMembers(owner, collection.identity.remoteId, members)
            wanted intersect members
        }

    private fun shellPlaylist(id: String, title: String, cookie: String): NeteasePlaylist {
        val shell = NeteasePlaylist("netease-$id", NeteaseOrigin.NETEASE, title, "", "", 0, 0, 0, title.take(1),
            emptyList(), isOwned = true)
        return runCatching { session.api.playlistPage(shell, cookie, session.account?.hasVipAccess == true, null).playlist }
            .getOrDefault(shell)
    }

    private fun targetsKey(owner: String) = "targets:$owner"
    private fun membersKey(owner: String, remoteId: String) = "members:$owner:$remoteId"

    private fun saveTargets(owner: String, collections: List<SourceCollection>) {
        val array = JSONArray()
        collections.forEach { value ->
            array.put(JSONObject().put("stableId", value.stableId).put("remoteId", value.identity.remoteId)
                .put("title", value.title).put("subtitle", value.subtitle).put("description", value.description)
                .put("count", value.count ?: -1).put("artworkUrl", value.artwork.url.orEmpty()))
        }
        runCatching { preferences.edit().putString(targetsKey(owner), array.toString()).apply() }
    }

    private fun readTargets(owner: String): List<SourceCollection>? {
        val encoded = preferences.getString(targetsKey(owner), null) ?: return null
        return runCatching {
            val array = JSONArray(encoded)
            (0 until array.length()).mapNotNull { index ->
                val value = array.optJSONObject(index) ?: return@mapNotNull null
                val remoteId = value.optString("remoteId")
                val stableId = value.optString("stableId")
                if (stableId.isBlank() || remoteId.isBlank()) return@mapNotNull null
                val count = value.optInt("count", -1).takeIf { it >= 0 }
                SourceCollection(TrackIdentity(NETEASE_SOURCE_ID, owner, remoteId), stableId,
                    value.optString("title"), value.optString("subtitle"), value.optString("description"), count,
                    SourceArtwork(value.optString("artworkUrl").takeIf(String::isNotBlank)), owned = true,
                    payload = SourcePayload("netease.playlist", 1, JSONObject().put("id", stableId).put("owned", true).toString()))
            }
        }.getOrNull()
    }

    private fun readMembers(owner: String, remoteId: String): Set<String>? =
        preferences.getStringSet(membersKey(owner, remoteId), null)?.toSet()

    private fun writeMembers(owner: String, remoteId: String, members: Set<String>) {
        runCatching { preferences.edit().putStringSet(membersKey(owner, remoteId), members.toSet()).apply() }
    }

    private fun updateMembers(owner: String, remoteId: String, stableIds: List<String>, add: Boolean) {
        val current = readMembers(owner, remoteId)?.toMutableSet() ?: return
        if (add) current += stableIds else current -= stableIds.toSet()
        writeMembers(owner, remoteId, current)
    }

    private fun invalidateMembers(owner: String, remoteId: String) {
        runCatching { preferences.edit().remove(membersKey(owner, remoteId)).apply() }
    }
}
package com.musicone.source.netease

import com.musicone.source.sdk.*
import org.json.JSONArray
import org.json.JSONObject

internal data class NeteaseArtistHit(val id: String, val name: String, val picUrl: String?, val alias: String = "")

internal data class NeteaseAlbumHit(val id: String, val name: String, val picUrl: String?, val artistName: String,
    val publishTime: Long = 0, val count: Int = 0, val description: String = "")

internal data class NeteaseFmTrack(val track: NeteaseTrack, val alg: String)
internal data class NeteaseLikedSongs(val userId: String, val playlistId: Long, val songIds: List<String>)

internal const val NETEASE_ALBUM_ID_PREFIX = "album-"

private fun JSONArray.objects(): List<JSONObject> = buildList { for (index in 0 until length()) optJSONObject(index)?.let(::add) }

internal fun JSONObject.parseSearchPlaylists(ownerUserId: String): List<NeteasePlaylist> =
    optJSONObject("result")?.optJSONArray("playlists")?.objects().orEmpty().map { value ->
        val id = value.optLong("id").toString()
        val title = value.optString("name").ifBlank { "网易云歌单" }
        NeteasePlaylist(
            id = "netease-$id", source = NeteaseOrigin.NETEASE, title = title,
            subtitle = value.optJSONObject("creator")?.optString("nickname").orEmpty().ifBlank { "网易云音乐" },
            description = value.optString("description").takeUnless { it.equals("null", ignoreCase = true) }.orEmpty(),
            count = value.optInt("trackCount").coerceAtLeast(0),
            artworkStart = 0, artworkEnd = 0, artworkMark = title.take(1), tracks = emptyList(),
            artworkUrl = value.optString("coverImgUrl").takeIf(String::isNotBlank)?.asNeteaseHttpsUrl(),
            isOwned = ownerUserId.isNotBlank() && value.optJSONObject("creator")?.optLong("userId")?.toString() == ownerUserId,
            isPlatformFavorites = value.optInt("specialType") == 5,
        )
    }

internal fun JSONObject.parseSearchArtists(): List<NeteaseArtistHit> =
    optJSONObject("result")?.optJSONArray("artists")?.objects().orEmpty().mapNotNull { value ->
        val id = value.optLong("id").takeIf { it > 0 }?.toString() ?: return@mapNotNull null
        NeteaseArtistHit(id, value.optString("name").ifBlank { "未知歌手" },
            value.artistImage("img1v1Url", "picUrl"),
            value.optJSONArray("alias")?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }.joinToString(" / ") }.orEmpty())
    }

internal fun JSONObject.parseSearchAlbums(): List<NeteaseAlbumHit> =
    optJSONObject("result")?.optJSONArray("albums")?.objects().orEmpty().mapNotNull { it.toAlbumHit() }

private fun JSONObject.toAlbumHit(): NeteaseAlbumHit? {
    val id = optLong("id").takeIf { it > 0 }?.toString() ?: return null
    val artistName = optJSONObject("artist")?.optString("name").orEmpty()
        .ifBlank { optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty() }
    return NeteaseAlbumHit(id, optString("name").ifBlank { "未知专辑" },
        optString("picUrl").takeIf(String::isNotBlank)?.asNeteaseHttpsUrl(), artistName,
        optLong("publishTime"), optInt("size").coerceAtLeast(0), optString("description").takeUnless { it.equals("null", true) }.orEmpty())
}

internal fun JSONObject.parseArtistAlbums(): List<NeteaseAlbumHit> =
    optJSONArray("hotAlbums")?.objects().orEmpty().mapNotNull { it.toAlbumHit() }

/** 官方「最近播放」歌曲列表：data.list[].data 为歌曲对象。 */
internal fun JSONObject.parseRecentSongList(hasVipAccess: Boolean = false): List<NeteaseTrack> =
    optJSONObject("data")?.optJSONArray("list")?.objects().orEmpty().mapNotNull { entry ->
        val song = entry.optJSONObject("data") ?: return@mapNotNull null
        if (song.optLong("id") <= 0L) return@mapNotNull null
        val privilege = song.optJSONObject("privilege") ?: entry.optJSONObject("privilege")
        song.toMusicTrack(privilege, hasVipAccess)
    }

internal data class NeteaseArtistProfile(val id: String, val name: String, val picUrl: String?, val description: String,
    val trackCount: Int, val albumCount: Int, val backgroundUrl: String?)

// 网易云的方形头像与歌手页大图是两个独立资源，缺图时才互相补位。
internal fun JSONObject.artistImage(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    val raw = (opt(key) as? String)?.trim().orEmpty()
    val url = if (raw.startsWith("//")) "https:$raw" else raw.asNeteaseHttpsUrl()
    url.takeIf { it.startsWith("https://", true) && runCatching { java.net.URI(it).host }.getOrNull() != null }
}

internal fun NeteaseArtistProfile.toEntity(reference: SourceEntityRef): SourceEntity {
    val avatar = picUrl ?: runCatching { JSONObject(reference.payload.encoded).artistImage("artworkUrl") }.getOrNull()
    return SourceEntity(reference, description, SourceArtwork(avatar), mapOf(
        "trackCount" to trackCount.toString(),
        "collectionCount" to albumCount.toString(),
        "albumCount" to albumCount.toString(),
        "sortOptions" to "popular,latest",
        "artworkUrl" to avatar.orEmpty(),
        "backgrounds" to JSONArray(listOfNotNull(backgroundUrl ?: avatar)).toString(),
    ))
}

internal fun JSONObject.parseArtistProfile(): NeteaseArtistProfile {
    val artist = optJSONObject("artist") ?: throw NeteaseApiException("网易云没有返回歌手信息")
    return NeteaseArtistProfile(artist.optLong("id").toString(), artist.optString("name").ifBlank { "未知歌手" },
        artist.artistImage("img1v1Url", "picUrl"),
        artist.optString("briefDesc").takeUnless { it.equals("null", true) }.orEmpty(),
        artist.optInt("musicSize").coerceAtLeast(0), artist.optInt("albumSize").coerceAtLeast(0),
        artist.artistImage("picUrl", "img1v1Url"))
}


internal fun JSONObject.parseArtistSongs(hasVipAccess: Boolean = false): List<NeteaseTrack> {
    val privilegeById = optJSONArray("privileges")?.objects().orEmpty()
        .associateBy { it.optLong("id").toString() }
    return optJSONArray("songs")?.objects().orEmpty().map { song ->
        song.toMusicTrack(privilegeById[song.optLong("id").toString()] ?: song.optJSONObject("privilege"), hasVipAccess)
    }
}

internal fun JSONObject.parseAlbumDetail(hasVipAccess: Boolean = false): Pair<NeteaseAlbumHit, List<NeteaseTrack>> {
    val album = optJSONObject("album") ?: throw NeteaseApiException("网易云没有返回专辑信息")
    val hit = NeteaseAlbumHit(album.optLong("id").toString(), album.optString("name").ifBlank { "未知专辑" },
        album.optString("picUrl").takeIf(String::isNotBlank)?.asNeteaseHttpsUrl(),
        album.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { album.optJSONArray("artists")?.optJSONObject(0)?.optString("name").orEmpty() }, album.optLong("publishTime"),
        album.optInt("size").coerceAtLeast(0), album.optString("description").takeUnless { it.equals("null", true) }.orEmpty())
    val privilegeById = optJSONArray("privileges")?.objects().orEmpty().associateBy { it.optLong("id").toString() }
    val songs = optJSONArray("songs")?.objects().orEmpty().map { song ->
        song.toMusicTrack(privilegeById[song.optLong("id").toString()] ?: song.optJSONObject("privilege"), hasVipAccess)
    }
    return hit to songs
}

/** 收藏专辑的列表在 data 字段；albums 只作兼容。 */
internal fun JSONObject.parseSubscribedAlbums(): List<NeteaseAlbumHit> =
    (optJSONArray("data") ?: optJSONArray("albums"))?.objects().orEmpty().mapNotNull { it.toAlbumHit() }

internal fun JSONObject.parseSimilarSongs(hasVipAccess: Boolean = false): List<NeteaseTrack> =
    optJSONArray("songs")?.objects().orEmpty().map { it.toMusicTrack(it.optJSONObject("privilege"), hasVipAccess) }

internal fun JSONObject.similarRecommendationTitle(fallback: String): String {
    val reason = optJSONArray("songs")?.optJSONObject(0)?.optString("recommendReason").orEmpty().trim()
    return reason.takeIf { it.isNotBlank() && it != "相似歌曲" && it != "相似推荐" } ?: fallback
}

/** 官方没给推荐理由时的标题，与 QQ 音乐叫法一致；歌名过长时省略，中日韩文字按两个字符宽计算。 */
internal fun neteaseSimilarFallbackTitle(seedTitle: String, maxUnits: Int = 26): String {
    val title = seedTitle.ifBlank { "这首歌" }
    fun units(char: Char) = if (char.code in 0x20..0x7E) 1 else 2
    if (title.sumOf(::units) <= maxUnits) return "听「$title」也会喜欢"
    var used = 0
    val kept = title.takeWhile { used += units(it); used <= maxUnits - 2 }
    return "听「$kept…」也会喜欢"
}

internal fun JSONObject.parseFmTracks(hasVipAccess: Boolean = false): List<NeteaseFmTrack> {
    val data = optJSONArray("data") ?: return emptyList()
    return data.objects().map { song ->
        NeteaseFmTrack(song.toMusicTrack(song.optJSONObject("privilege"), hasVipAccess), song.optString("alg"))
    }
}

internal fun JSONObject.parseHeartTracks(hasVipAccess: Boolean = false): List<NeteaseFmTrack> =
    optJSONArray("data")?.objects().orEmpty().mapNotNull { item ->
        item.optJSONObject("songInfo")?.takeIf { it.optLong("id") > 0L }
            ?.let { song -> NeteaseFmTrack(song.toMusicTrack(song.optJSONObject("privilege"), hasVipAccess), item.optString("alg")) }
    }

internal fun NeteaseArtistHit.toEntity() = SourceEntity(
    SourceEntityRef(id, name, "artist", SourcePayload("netease.artist", 1,
        JSONObject().put("id", id).put("name", name).put("artworkUrl", picUrl.orEmpty()).toString())),
    alias, SourceArtwork(picUrl))

internal fun NeteaseAlbumHit.toCollection(account: String?) = SourceCollection(
    TrackIdentity(NETEASE_SOURCE_ID, account, NETEASE_ALBUM_ID_PREFIX + id), "netease-" + NETEASE_ALBUM_ID_PREFIX + id,
    name, artistName, description, count, SourceArtwork(picUrl), owned = false,
    payload = SourcePayload("netease.album", 1, JSONObject().put("albumId", id).put("title", name)
        .put("artist", artistName).put("artworkUrl", picUrl.orEmpty()).put("description", description).toString()))

private fun numericIdOrNull(value: String?): String? = value?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }

/** 专辑集合从 payload、稳定 ID 或远端 ID 还原专辑 ID；不是专辑返回 null。 */
internal fun neteaseAlbumId(collection: SourceCollection): String? {
    val payload = runCatching { JSONObject(collection.payload.encoded) }.getOrNull()
    if (collection.payload.format == "netease.album") {
        numericIdOrNull(payload?.optString("albumId"))?.let { return it }
    }
    if (collection.payload.format == "musicone.provider-data" && payload != null) {
        if (payload.optString("templateEntityPayloadFormat") == "netease.album") {
            val nested = runCatching { JSONObject(payload.optString("templateEntityPayload")) }.getOrNull()
            numericIdOrNull(nested?.optString("albumId"))?.let { return it }
        }
        if (payload.optString("templateEntityKind") == "album") {
            numericIdOrNull(payload.optString("templateEntityId"))?.let { return it }
        }
    }
    val stablePrefix = "netease-" + NETEASE_ALBUM_ID_PREFIX
    if (collection.stableId.startsWith(stablePrefix)) {
        numericIdOrNull(collection.stableId.removePrefix(stablePrefix))?.let { return it }
    }
    if (collection.identity.remoteId.startsWith(NETEASE_ALBUM_ID_PREFIX)) {
        numericIdOrNull(collection.identity.remoteId.removePrefix(NETEASE_ALBUM_ID_PREFIX))?.let { return it }
    }
    return null
}

internal fun neteaseAlbumFromPayload(collection: SourceCollection): NeteaseAlbumHit? {
    val id = neteaseAlbumId(collection) ?: return null
    return NeteaseAlbumHit(id, collection.title, collection.artwork.url, collection.subtitle,
        count = collection.count ?: 0, description = collection.description)
}

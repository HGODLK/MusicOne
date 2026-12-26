package com.musicone.source.kugou

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.parseKugouSearchTracks(hasVipAccess: Boolean): List<MusicTrack> =
    optJSONObject("data")?.optJSONArray("lists")?.kugouObjects { it.toKugouTrack(hasVipAccess) }.orEmpty()

internal fun JSONObject.parseKugouRecommendedPlaylists(hasVipAccess: Boolean): List<MusicPlaylist> =
    optJSONObject("plist")?.optJSONObject("list")?.optJSONArray("info")?.kugouObjects { item ->
        item.toKugouPlaylist(hasVipAccess)
    }.orEmpty()

internal fun JSONObject.parseKugouPlaylistTracks(hasVipAccess: Boolean): List<MusicTrack> =
    optJSONObject("data")?.optJSONArray("info")?.kugouObjects { it.toKugouTrack(hasVipAccess) }.orEmpty()

internal fun JSONObject.parseKugouSearchPlaylists(): List<MusicPlaylist> =
    optJSONObject("data")?.optJSONArray("info")?.kugouObjects { it.toKugouPlaylist(false) }.orEmpty()

internal fun JSONObject.parseKugouSearchAlbums(): List<MusicPlaylist> =
    optJSONObject("data")?.optJSONArray("info")?.kugouObjects { item ->
        val id = item.firstKugouString("albumid", "album_id")
        if (id.isBlank()) throw PlatformApiException("酷狗音乐返回了无效专辑")
        val title = cleanKugouText(item.firstKugouString("albumname", "album_name")).ifBlank { "酷狗音乐专辑" }
        val colors = kugouArtworkColors(id)
        MusicPlaylist(
            id = "kugou-album:$id", source = MusicSource.KUGOU, title = title,
            subtitle = "专辑 · ${cleanKugouText(item.firstKugouString("singername", "author_name")).ifBlank { "未知歌手" }}",
            description = cleanKugouText(item.firstKugouString("intro")),
            count = item.firstKugouInt("songcount", "count"),
            artworkStart = colors.first, artworkEnd = colors.second, artworkMark = title.take(1),
            tracks = emptyList(), artworkUrl = item.firstKugouString("imgurl", "cover").kugouArtworkUrl(),
        )
    }.orEmpty()

internal fun JSONObject.toKugouTrack(hasVipAccess: Boolean): MusicTrack {
    val qualities = kugouQualityHashes()
    val fallbackHash = qualities.values.firstOrNull().orEmpty()
    // 歌曲主 ID 保持用原始 hash，防止补齐高音质 hash 后导致收藏和缓存对不上
    val identityHash = firstKugouString("FileHash", "filehash", "hash", "Hash")
        .takeIf { value -> qualities.values.any { it.equals(value, ignoreCase = true) } } ?: fallbackHash
    val songId = firstKugouString("MixSongID", "mixsongid", "album_audio_id", "audio_id", "audioid", "ID", "id")
    if (fallbackHash.isBlank() && songId.isBlank()) throw PlatformApiException("酷狗音乐返回了无效歌曲")
    val fileName = firstKugouString("FileName", "filename", "name")
    val explicitTitle = firstKugouString("SongName", "songname", "song_name")
    val explicitArtist = firstKugouString("SingerName", "singername", "author_name")
    val split = fileName.split(" - ", limit = 2)
    val title = cleanKugouText(explicitTitle.ifBlank { split.getOrNull(1).orEmpty().ifBlank { fileName } })
        .replace(Regex("\\.(mp3|flac|ogg|wav)$", RegexOption.IGNORE_CASE), "")
    val artist = cleanKugouText(explicitArtist.ifBlank { split.firstOrNull().orEmpty() }).ifBlank { "未知歌手" }
    val trans = optJSONObject("trans_param") ?: optJSONObject("TransParam")
    val rawAccess = kugouTrackAccessInfo()
    val access = kugouTrackAccess(rawAccess?.purchased == true, rawAccess?.paidOnly == true,
        rawAccess?.needsVip == true, hasVipAccess, rawAccess?.trialAvailable == true)
    // 云歌单里的 ID/fileid 是收藏记录 ID，不能当成歌曲 ID 传给播放接口
    // audio_id 是录音编号，与 MixSongID 不是一套；缺编号时留空，由播放和上报按需补查，避免记到别的歌上
    val albumAudioId = firstKugouString("MixSongID", "mixsongid", "album_audio_id")
    val albumId = firstKugouString("AlbumID", "album_id", "albumid")
        .ifBlank { optJSONObject("albuminfo")?.opt("id")?.toString().orEmpty() }
    val artwork = firstKugouString("Image", "image", "cover", "imgurl")
        .ifBlank { trans?.firstKugouString("union_cover").orEmpty() }
        .kugouArtworkUrl()
    val colors = kugouArtworkColors(fallbackHash)
    return MusicTrack(
        id = "kugou-${identityHash.ifBlank { "missing-$songId" }}",
        source = MusicSource.KUGOU,
        title = title.ifBlank { "未知歌曲" },
        artists = artist,
        album = cleanKugouText(firstKugouString("AlbumName", "albumname", "album_name", "remark")),
        durationMs = if (has("timelen")) firstKugouLong("timelen") else
            firstKugouLong("Duration", "duration").let { if (it in 1..99_999) it * 1_000 else it },
        artworkStart = colors.first,
        artworkEnd = colors.second,
        artworkMark = title.take(1),
        previewUrl = "",
        artworkUrl = artwork,
        catalogId = albumAudioId,
        mediaId = albumId,
        qualityIds = qualities,
        accessBadge = access.badge,
        trialAvailable = access.trialAvailable,
        playable = true,
        kugouAccess = rawAccess,
    ).withKugouTrackReferences(this)
}

internal fun kugouTrackAccess(
    purchased: Boolean,
    paidOnly: Boolean,
    needsVip: Boolean,
    hasVipAccess: Boolean,
    trialAvailable: Boolean,
): MusicTrackAccess {
    val badge = when {
        purchased -> null
        needsVip -> if (hasVipAccess) null else MusicAccessBadge.VIP
        paidOnly -> MusicAccessBadge.PAID
        else -> null
    }
    return MusicTrackAccess(badge, badge != null && trialAvailable, true)
}

private fun JSONObject.toKugouPlaylist(hasVipAccess: Boolean): MusicPlaylist {
    val id = firstKugouString("specialid", "special_id", "global_collection_id")
    if (id.isBlank()) throw PlatformApiException("酷狗音乐返回了无效歌单")
    val title = firstKugouString("specialname", "name").ifBlank { "酷狗音乐歌单" }
    val colors = kugouArtworkColors(id)
    return MusicPlaylist(
        id = "kugou-$id",
        source = MusicSource.KUGOU,
        title = title,
        subtitle = firstKugouString("username", "nickname").ifBlank { "酷狗音乐推荐" },
        description = firstKugouString("intro").ifBlank { "来自酷狗音乐的推荐" },
        count = firstKugouInt("songcount", "count"),
        artworkStart = colors.first,
        artworkEnd = colors.second,
        artworkMark = title.take(1),
        tracks = optJSONArray("songs")?.kugouObjects { it.toKugouTrack(hasVipAccess) }.orEmpty(),
        artworkUrl = firstKugouString("imgurl", "pic").kugouArtworkUrl(),
    )
}

private fun JSONObject.firstKugouString(vararg names: String): String = names.firstNotNullOfOrNull { name ->
    if (!has(name) || isNull(name)) null else opt(name)?.toString()?.trim()?.takeIf(String::isNotBlank)
}.orEmpty()

private fun JSONObject.firstKugouInt(vararg names: String): Int = names.firstNotNullOfOrNull { name ->
    if (!has(name) || isNull(name)) null else opt(name)?.toString()?.toDoubleOrNull()?.toInt()
} ?: 0

private fun JSONObject.firstKugouLong(vararg names: String): Long = names.firstNotNullOfOrNull { name ->
    if (!has(name) || isNull(name)) null else opt(name)?.toString()?.toDoubleOrNull()?.toLong()
} ?: 0L

private fun <T> JSONArray.kugouObjects(transform: (JSONObject) -> T): List<T> = buildList {
    for (index in 0 until length()) optJSONObject(index)?.let { item ->
        runCatching { transform(item) }.getOrNull()?.let(::add)
    }
}

private fun cleanKugouText(value: String): String = value
    .replace(Regex("<[^>]+>"), "")
    .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
    .trim()

private fun String.kugouArtworkUrl(): String? = trim().takeIf(String::isNotBlank)?.let {
    it.replace("{size}", "500").replaceFirst("http://", "https://")
}

private fun kugouArtworkColors(key: String): Pair<Long, Long> {
    val palettes = listOf(
        0xFFF1A14BL to 0xFF9A5138L,
        0xFFF4BA67L to 0xFF7A6541L,
        0xFFE59065L to 0xFF70475EL,
        0xFFF2C57CL to 0xFF5A746EL,
    )
    return palettes[(key.hashCode() and Int.MAX_VALUE) % palettes.size]
}


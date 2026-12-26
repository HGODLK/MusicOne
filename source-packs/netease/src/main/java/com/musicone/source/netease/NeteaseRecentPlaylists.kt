package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.SourceCollection
import com.musicone.source.sdk.SourceTrackDetails
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

private const val FROM_PLAYLIST = "fromPlaylist"
private const val MAX_RECENT_PLAYLISTS = 100

/** 一条最近播放的歌单；playedAt 是毫秒时间戳，未知为 0。 */
internal data class NeteaseRecentPlaylist(val playlist: NeteasePlaylist, val playedAt: Long)

/** 官方「最近播放」歌单列表：data.list[].data 为歌单对象，playTime 是播放时间。 */
internal fun JSONObject.parseRecentPlaylists(ownerUserId: String): List<NeteaseRecentPlaylist> {
    val entries = optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
    return (0 until entries.length()).mapNotNull { index ->
        val entry = entries.optJSONObject(index) ?: return@mapNotNull null
        val value = entry.optJSONObject("data")?.takeIf { it.optLong("id") > 0L } ?: return@mapNotNull null
        val playlist = JSONObject().put("playlist", JSONArray().put(value)).parseUserPlaylists(ownerUserId).firstOrNull()
        playlist?.let { NeteaseRecentPlaylist(it, entry.optLong("playTime").coerceAtLeast(0L)) }
    }
}

/** 官方与本机记录合并：同一歌单只留最近的一条，新的在前；歌单资料优先用官方的。 */
internal fun mergeRecentPlaylists(remote: List<NeteaseRecentPlaylist>, local: List<NeteaseRecentPlaylist>): List<NeteasePlaylist> =
    (remote + local).groupBy { it.playlist.remoteId() }.values
        .map { same -> NeteaseRecentPlaylist(same.first().playlist, same.maxOf { it.playedAt }) }
        .sortedByDescending { it.playedAt }.take(MAX_RECENT_PLAYLISTS).map { it.playlist }

/**
 * 给歌单里的歌附上“来自哪个歌单”，宿主会随歌曲原样保存，播放时再读出来。
 * 专辑和“我喜欢的音乐”不附：前者不是歌单，后者在“我的”页已有固定入口。
 */
internal fun SourceTrackDetails.withPlaylistOrigin(collection: SourceCollection): SourceTrackDetails {
    if (collection.accountFavorites || neteaseAlbumId(collection) != null || payload.format != "netease.track") return this
    val id = collection.toNetease().remoteId().toLongOrNull()?.takeIf { it > 0L } ?: return this
    val value = runCatching { JSONObject(payload.encoded) }.getOrNull() ?: return this
    value.put(FROM_PLAYLIST, JSONObject().put("id", id).put("name", collection.title).put("trackCount", collection.count ?: 0)
        .put("coverImgUrl", collection.artwork.url.orEmpty()))
    return copy(payload = payload.copy(encoded = value.toString()))
}

/** 歌曲来自哪个歌单；没有标记时为空。 */
internal fun SourceTrackDetails.playlistOrigin(): JSONObject? {
    if (payload.format != "netease.track") return null
    return runCatching { JSONObject(payload.encoded).optJSONObject(FROM_PLAYLIST) }.getOrNull()?.takeIf { it.optLong("id") > 0L }
}

/** 本机播放过的歌单，按账号分开；结构与官方列表相同，读取共用同一个解析。 */
internal class NeteaseRecentPlaylistStore(private val file: File) {
    constructor(context: Context) : this(File(context.filesDir, "netease-recent-playlists.json"))

    @Synchronized fun load(accountId: String): List<NeteaseRecentPlaylist> =
        JSONObject().put("data", JSONObject().put("list", read().optJSONArray(accountId) ?: JSONArray())).parseRecentPlaylists("")

    @Synchronized fun record(accountId: String, origin: JSONObject, playedAt: Long) {
        val root = read()
        val previous = root.optJSONArray(accountId) ?: JSONArray()
        val next = JSONArray().put(JSONObject().put("playTime", playedAt).put("data", origin))
        for (index in 0 until previous.length()) {
            if (next.length() >= MAX_RECENT_PLAYLISTS) break
            val entry = previous.optJSONObject(index) ?: continue
            if (entry.optJSONObject("data")?.optLong("id") != origin.optLong("id")) next.put(entry)
        }
        file.parentFile?.mkdirs()
        file.writeText(root.put(accountId, next).toString(), Charsets.UTF_8)
    }

    private fun read(): JSONObject =
        runCatching { if (file.isFile) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject() }.getOrDefault(JSONObject())
}

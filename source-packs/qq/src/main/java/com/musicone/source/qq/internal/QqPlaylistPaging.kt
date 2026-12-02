package com.musicone.source.qq.internal

import org.json.JSONObject

internal fun qqPlaylistPageRequest(playlist: MusicPlaylist, offset: Int, cookie: String): JSONObject =
    // 这个接口传移动端 comm 会导致歌曲 type 错乱，改用网页端参数（ct=19, cv=0），保留登录认证字段并去掉移动端 v 字段
    JSONObject().put("comm", qqPlaybackComm(cookie).put("ct", 19).put("cv", 0).apply { remove("v") }).put("playlist", JSONObject()
        .put("module", "music.srfDissInfo.DissInfo").put("method", "CgiGetDiss")
        .put("param", JSONObject()
            .put("disstid", if (playlist.id == QQ_FAVORITES_PLAYLIST_ID) 0L else playlist.remoteId().toLong())
            .put("dirid", if (playlist.id == QQ_FAVORITES_PLAYLIST_ID) 201 else 0)
            .put("song_begin", offset).put("song_num", PLAYLIST_TRACK_PAGE_SIZE)
            .put("tag", true).put("userinfo", true).put("orderlist", true).put("onlysonglist", false)))

internal class QqPlaylistPaging(
    private val request: (JSONObject, String) -> JSONObject = { body, cookie ->
        JSONObject(PlatformHttp.postJson("https://u.y.qq.com/cgi-bin/musicu.fcg", body.toString(), cookie,
            mapOf("Referer" to "https://y.qq.com/", "User-Agent" to "QQMusic 2005000982(android 14)")).text)
    },
) {
    /** 只拉 1 首歌来拿完整歌单标题，省得为了修标题把整页歌曲都拉下来。 */
    fun title(playlist: MusicPlaylist, cookie: String): String? {
        val body = qqPlaylistPageRequest(playlist, 0, cookie)
        body.getJSONObject("playlist").getJSONObject("param").put("song_num", 1)
        val root = request(body, cookie)
        val response = root.optJSONObject("playlist") ?: return null
        if (root.optInt("code", 0) != 0 || response.optInt("code", -1) != 0) return null
        val data = response.optJSONObject("data") ?: return null
        if (data.optInt("code", 0) != 0 || data.optInt("subcode", 0) != 0) return null
        val info = data.optJSONObject("dirinfo") ?: return null
        return info.optString("title").ifBlank { info.optString("dissname") }.takeIf(String::isNotBlank)
    }

    fun page(playlist: MusicPlaylist, cookie: String, hasVipAccess: Boolean, offset: Int,
        resolveAccess: Boolean = true): PlaylistTrackPage {
        val root = request(qqPlaylistPageRequest(playlist, offset, cookie), cookie)
        val response = root.optJSONObject("playlist") ?: throw PlatformApiException("QQ 音乐没有返回歌单内容")
        if (root.optInt("code", 0) != 0 || response.optInt("code", -1) != 0) {
            throw PlatformApiException("QQ 音乐歌单内容加载失败")
        }
        val data = response.getJSONObject("data")
        val page = data.parseQqPlaylistTrackPage(playlist, hasVipAccess, offset)
        if (!resolveAccess) return page
        return page.copy(playlist = page.playlist.copy(
            tracks = QqTrackAccessResolver().resolve(page.playlist.tracks, cookie)))
    }
}

internal fun JSONObject.parseQqPlaylistTrackPage(
    fallback: MusicPlaylist, hasVipAccess: Boolean, offset: Int,
): PlaylistTrackPage {
    if (optInt("code", 0) != 0 || optInt("subcode", 0) != 0) {
        throw PlatformApiException("QQ 音乐歌单内容加载失败")
    }
    val info = optJSONObject("dirinfo") ?: JSONObject()
    val songs = optJSONArray("songlist")
        ?: org.json.JSONArray().takeIf { isEmptyQqPlaylistPage(offset) }
        ?: throw PlatformApiException("QQ 音乐没有返回歌单歌曲")
    // 转成旧版字段结构，复用原来的歌单详情解析逻辑
    val legacy = JSONObject().put("dissname", info.optString("title").ifBlank { info.optString("dissname") })
        .put("nickname", info.optJSONObject("creator")?.optString("nick").orEmpty())
        .put("desc", info.optString("desc")).put("songnum", optInt("total_song_num", fallback.count))
        .put("logo", info.optString("picurl").ifBlank { info.optString("cover") }).put("songlist", songs)
    val detail = JSONObject().put("cdlist", org.json.JSONArray().put(legacy)).parseQqPlaylist(fallback, hasVipAccess)
    return PlaylistTrackPage(detail, nextPlaylistTrackCursor(offset, songs.length(), detail.count,
        if (has("hasmore")) optInt("hasmore") != 0 else null))
}

/** 歌单（含“我喜欢”）删空后首页可能不带 songlist；只有总数明确为 0 时才按空歌单处理，其他残缺响应照常报错。 */
private fun JSONObject.isEmptyQqPlaylistPage(offset: Int): Boolean =
    offset == 0 && (!has("songlist") || isNull("songlist")) &&
        opt("total_song_num")?.toString()?.toLongOrNull() == 0L

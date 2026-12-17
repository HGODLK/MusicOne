package com.musicone.source.qq.internal

import org.json.JSONArray
import org.json.JSONObject

/** 收藏专辑按个人资产接口分页读取（与收藏歌单同源，每页 50 条，sin／ein 为闭区间索引）。 */
internal const val QQ_COLLECTED_ALBUM_PAGE_SIZE = 50
private const val QQ_PROFILE_ORDER_ASSET_API = "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg"

/** 一页收藏专辑的解析结果：total 为服务端总数，received 为本页原始条数（无效条目也计入，保证翻页前进）。 */
internal data class QqCollectedAlbumPage(val total: Int, val received: Int, val albums: List<MusicPlaylist>)

/** 读取收藏专辑：与收藏歌单同用 fcg_get_profile_order_asset.fcg（cid=205360956），reqtype=2 对应收藏的专辑。 */
internal fun qqCollectedAlbumReadUrl(userId: String, offset: Int, size: Int): String {
    val query = linkedMapOf(
        "format" to "json",
        "inCharset" to "utf8",
        "outCharset" to "utf-8",
        "platform" to "yqq.json",
        "needNewCode" to "0",
        "loginUin" to userId,
        "hostUin" to "0",
        "notice" to "0",
        "g_tk" to "5381",
        "ct" to "20",
        "cid" to "205360956",
        "userid" to userId,
        "reqtype" to "2",
        "sin" to offset.toString(),
        "ein" to (offset + size - 1).toString(),
    ).entries.joinToString("&") { (key, value) -> "${key.urlEncoded()}=${value.urlEncoded()}" }
    return "$QQ_PROFILE_ORDER_ASSET_API?$query"
}

internal fun parseQqCollectedAlbumPage(rawText: String): QqCollectedAlbumPage {
    val response = JSONObject(rawText.stripQqJsonp())
    val code = response.opt("code")?.toString()?.trim()?.toIntOrNull() ?: -1
    val data = response.optJSONObject("data")
    if (code != 0 || data == null) {
        val detail = if (code != 0) "收藏的专辑加载失败（$code）" else "收藏的专辑加载失败"
        throw PlatformApiException(detail, code)
    }
    val items = data.optJSONArray("albumlist") ?: data.optJSONArray("v_list") ?: JSONArray()
    val albums = (0 until items.length()).mapNotNull { index -> items.optJSONObject(index)?.toQqCollectedAlbum() }
    val total = data.optInt("totalalbum", data.optInt("number", albums.size))
    return QqCollectedAlbumPage(total = total, received = items.length(), albums = albums)
}

/** 逐页读取全部收藏专辑；fetch 负责发出请求，便于单测替换网络。 */
internal fun collectedQqAlbums(cookie: String, userId: String, fetch: (String) -> String): List<MusicPlaylist> {
    if (cookie.isBlank() || userId.isBlank()) throw PlatformApiException("请先登录 QQ 音乐", 301)
    val albums = mutableListOf<MusicPlaylist>()
    var offset = 0
    while (true) {
        val page = parseQqCollectedAlbumPage(fetch(qqCollectedAlbumReadUrl(userId, offset, QQ_COLLECTED_ALBUM_PAGE_SIZE)))
        albums += page.albums
        offset += page.received
        if (page.received == 0 || offset >= page.total) break
    }
    return albums.distinctBy(MusicPlaylist::id)
}

internal fun fetchQqCollectedAlbums(cookie: String, userId: String): List<MusicPlaylist> =
    collectedQqAlbums(cookie, userId) { url ->
        PlatformHttp.get(
            url,
            cookie,
            mapOf(
                "Referer" to "https://y.qq.com/",
                "Origin" to "https://y.qq.com",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            ),
        ).text
    }

/** 从不同入口传入的集合标识中提取 QQ 专辑 MID（兼容 qq-album-、qq:album: 与实体载荷）。 */
internal fun qqAlbumMidOrNull(stableId: String, remoteId: String?, payload: String?): String? {
    val fromStable = when {
        stableId.startsWith(QQ_SEARCH_ALBUM_PREFIX) -> stableId.removePrefix(QQ_SEARCH_ALBUM_PREFIX)
        stableId.startsWith("com.musicone.source.qq:album:") -> stableId.removePrefix("com.musicone.source.qq:album:")
        stableId.startsWith("qq:album:") -> stableId.removePrefix("qq:album:")
        else -> ""
    }.trim()
    if (fromStable.isNotBlank()) return fromStable
    val remote = remoteId.orEmpty().trim()
    val fromRemote = when {
        remote.startsWith("album-") -> remote.removePrefix("album-")
        remote.startsWith("album:") -> remote.removePrefix("album:")
        else -> ""
    }.trim()
    if (fromRemote.isNotBlank()) return fromRemote
    val json = payload?.takeIf(String::isNotBlank)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
    if (json.optString("templateEntityKind") == "album") {
        json.optString("templateEntityId").trim().takeIf(String::isNotBlank)?.let { return it }
    }
    return null
}

/** 收藏／取消收藏专辑：官方模块 music.musicasset.AlbumFavWrite，方法 FavAlbum／CancelFavAlbum，参数 v_albumMid 为数组。 */
internal fun qqCollectedAlbumWriteRequest(cookie: String, albumMid: String, collected: Boolean): JSONObject =
    JSONObject()
        .put("comm", qqPlaybackComm(cookie))
        .put("req_0", JSONObject()
            .put("module", "music.musicasset.AlbumFavWrite")
            .put("method", if (collected) "FavAlbum" else "CancelFavAlbum")
            .put("param", JSONObject().put("v_albumMid", JSONArray().put(albumMid))))

/** 与歌单收藏一致：外层、子请求与结果码都为 0 才算成功；官方写入结果为 result／reason。 */
internal fun requireQqCollectedAlbumWriteSuccess(response: JSONObject) {
    val topCode = response.optInt("code", -1)
    val request = response.optJSONObject("req_0")
    val requestCode = request?.optInt("code", -1) ?: -1
    val data = request?.optJSONObject("data")
    val result = data?.optInt("result", -1) ?: -1
    if (topCode != 0 || requestCode != 0 || result != 0) {
        val errorCode = listOf(result, requestCode, topCode).firstOrNull { it != 0 } ?: -1
        val reason = data?.optString("reason").orEmpty()
            .ifBlank { request?.optString("message").orEmpty() }
            .ifBlank { "专辑收藏同步失败（$errorCode），请稍后重试" }
        throw PlatformApiException(reason, errorCode)
    }
}

internal fun setQqCollectedAlbum(cookie: String, albumMid: String, collected: Boolean) {
    if (qqPersonalizedAccountId(cookie).isBlank() || qqCredentialMusicKey(cookie).isBlank()) {
        throw PlatformApiException("请先登录 QQ 音乐", 301)
    }
    if (albumMid.isBlank()) throw PlatformApiException("这张专辑不支持收藏")
    requireQqCollectedAlbumWriteSuccess(postQqMusicU(cookie, qqCollectedAlbumWriteRequest(cookie, albumMid, collected)))
}

private fun postQqMusicU(cookie: String, request: JSONObject): JSONObject = JSONObject(
    PlatformHttp.postJson(QQ_MUSIC_U_API, request.toString(), cookie, mapOf(
        "Referer" to "https://y.qq.com/",
        "Origin" to "https://y.qq.com",
        "User-Agent" to QQ_ANDROID_USER_AGENT,
    )).text,
)

private fun String.stripQqJsonp(): String {
    val start = indexOf('{')
    val end = lastIndexOf('}')
    return if (start >= 0 && end >= start) substring(start, end + 1) else this
}

/** 专辑条目使用与搜索专辑相同的 ID（qq-album-MID），进入详情时复用 QqAlbumRepository；专辑标记由宿主按分区补上。 */
private fun JSONObject.toQqCollectedAlbum(): MusicPlaylist? {
    val mid = optString("albummid").ifBlank { optString("mid") }.trim()
    val title = optString("albumname").ifBlank { optString("name") }.trim()
    if (mid.isBlank() || title.isBlank()) return null
    val singers = optString("singername").trim().ifBlank {
        optJSONArray("v_singer")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.optString("name")?.trim()?.takeIf(String::isNotBlank)
            }.joinToString("、")
        }.orEmpty()
    }
    val colors = qqArtworkColors(title)
    return MusicPlaylist(
        id = QQ_SEARCH_ALBUM_PREFIX + mid,
        source = MusicSource.QQ,
        title = title,
        subtitle = singers,
        description = "",
        count = optInt("songnum", 0),
        artworkStart = colors.first,
        artworkEnd = colors.second,
        artworkMark = title.take(1),
        tracks = emptyList(),
        artworkUrl = qqCollectedAlbumCover(optString("url").ifBlank { optString("logo") }, mid),
    )
}

private fun qqCollectedAlbumCover(logo: String, mid: String): String {
    val value = logo.trim()
    return when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("http://") -> value.replaceFirst("http://", "https://")
        value.startsWith("https://") -> value
        else -> "https://y.gtimg.cn/music/photo_new/T002R500x500M000$mid.jpg"
    }
}

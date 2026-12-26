package com.musicone.source.netease

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal data class NeteaseCaptchaResult(
    val message: String,
    val cookie: String,
)

internal data class NeteaseLoginResult(
    val cookie: String,
    val account: NeteaseAccount,
)

internal data class NeteaseQrCode(
    val key: String,
    val url: String,
    val cookie: String,
)

internal data class NeteaseQrCheckResult(
    val status: NeteaseQrLoginStatus,
    val message: String,
    val cookie: String,
    val account: NeteaseAccount? = null,
)

internal class NeteaseApiException(
    message: String,
    val apiCode: Int? = null,
) : Exception(message)

internal class NeteaseApiClient(
    private val deviceId: () -> String = { fallbackDeviceId },
) {
    private val lyricRequests = NeteaseLyricRequests()
    private val sms = NeteaseSmsLoginClient()
    fun sendCaptcha(phone: String, countryCode: String, deviceId: String, cookie: String = ""): NeteaseCaptchaResult {
        val (number, country) = normalizePhone(phone, countryCode)
        return sms.sendCaptcha(number, country, cookie)
    }

    fun loginByCaptcha(phone: String, countryCode: String, captcha: String, deviceId: String, cookie: String): NeteaseLoginResult {
        val (number, country) = normalizePhone(phone, countryCode)
        val code = captcha.trim()
        if (code.length !in 4..10 || code.any { !it.isDigit() }) throw NeteaseApiException("请输入正确的验证码")
        val credential = sms.login(number, country, code, cookie)
        return NeteaseLoginResult(credential, account(credential))
    }

    fun account(cookie: String): NeteaseAccount {
        if (cookie.isBlank()) throw NeteaseApiException("尚未登录", 301)
        val response = getJson(ACCOUNT_API, cookie)
        response.requireSuccess("登录状态检查失败")
        val summary = response.toMusicAccount()
        return runCatchingCancellable {
            val details = getJson("$USER_DETAIL_API/${summary.userId}", cookie).also {
                it.requireSuccess("用户资料加载失败")
            }.toMusicAccount()
            details.copy(hasVipAccess = summary.hasVipAccess || details.hasVipAccess,
                confirmedMusicMembership = true.takeIf {
                    summary.confirmedMusicMembership == true || details.confirmedMusicMembership == true
                })
        }.getOrDefault(summary)
    }

    fun userDetail(userId: String, cookie: String): JSONObject {
        requireNumericId(userId, "用户")
        return getJson("$USER_DETAIL_API/$userId", cookie)
    }

    fun createQrCode(cookie: String = ""): NeteaseQrCode {
        val response = postForm(
            url = QR_KEY_API,
            values = mapOf("type" to "3"),
            cookie = cookie,
            headers = mapOf("User-Agent" to QR_LOGIN_USER_AGENT),
        )
        response.body.requireSuccess("二维码生成失败")
        val key = response.body.optString("unikey")
            .ifBlank { response.body.optJSONObject("data")?.optString("unikey").orEmpty() }
        if (key.isBlank()) throw NeteaseApiException("网易云没有返回二维码凭据")
        return NeteaseQrCode(
            key = key,
            url = "https://music.163.com/login?codekey=${key.formEncoded()}",
            cookie = mergeCookies(cookie, response.cookie),
        )
    }

    fun checkQrCode(key: String, cookie: String): NeteaseQrCheckResult {
        if (key.isBlank()) throw NeteaseApiException("二维码凭据无效")
        val response = postForm(
            url = QR_CHECK_API,
            values = mapOf("key" to key, "type" to "3"),
            cookie = cookie,
            headers = mapOf("User-Agent" to QR_LOGIN_USER_AGENT),
        )
        val code = response.body.optInt("code", -1)
        val mergedCookie = mergeCookies(cookie, response.cookie, response.body.optString("cookie"))
        response.body.throwIfNeteaseSecurityVerificationRequired(mergedCookie)
        val status = qrLoginStatus(code) ?: throw NeteaseApiException(
            response.body.apiMessage().ifBlank { "二维码登录失败（$code）" },
            code.takeIf { it > 0 },
        )
        val message = when (status) {
            NeteaseQrLoginStatus.WAITING_SCAN -> "请使用网易云音乐扫码"
            NeteaseQrLoginStatus.WAITING_CONFIRM -> "已扫码，请在手机上确认"
            NeteaseQrLoginStatus.EXPIRED -> "二维码已过期，请刷新"
            else -> response.body.apiMessage()
        }
        if (code != 803) return NeteaseQrCheckResult(status, message, mergedCookie)
        if (mergedCookie.isBlank()) throw NeteaseApiException("网易云没有返回登录凭据")
        return NeteaseQrCheckResult(status, "登录成功", mergedCookie, account(mergedCookie))
    }

    fun search(query: String, cookie: String, hasVipAccess: Boolean = false): List<NeteaseTrack> {
        val normalized = query.trim()
        if (normalized.isBlank()) return emptyList()
        val forward = JSONObject()
            .put("method", "POST")
            .put("url", "http://music.163.com/api/cloudsearch/pc")
            .put("params", JSONObject().put("s", normalized).put("type", 1).put("offset", 0).put("limit", 20))
        val response = postForm(
            url = SEARCH_API,
            values = mapOf("eparams" to NeteaseCrypto.encryptLinux(forward.toString())),
            cookie = cookie,
        ).body
        response.requireSuccess("搜索失败")
        val tracks = response.parseSearchTracks(hasVipAccess)
        // 搜索结果没返回播放权限时，批量查一次歌曲详情补齐；查不到就保持未知，不要光靠 VIP 标记猜权限
        val missing = response.optJSONObject("result")?.optJSONArray("songs")?.let { songs ->
            (0 until songs.length()).mapNotNull { index ->
                songs.optJSONObject(index)?.takeIf { it.optJSONObject("privilege") == null }
                    ?.optLong("id")?.takeIf { it > 0L }?.toString()
            }
        }.orEmpty()
        if (missing.isEmpty()) return tracks
        val details = try { songDetails(missing, cookie, hasVipAccess).associateBy { it.id } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return tracks }
        return tracks.map { details[it.id] ?: it }
    }

    fun recommendedPlaylists(cookie: String, limit: Int = 8, page: Int = 0): List<NeteasePlaylist> {
        val response = getJson("$RECOMMENDED_API?limit=30", cookie)
        response.requireSuccess("推荐歌单加载失败")
        return recommendationWindow(response.parseRecommendedPlaylists(), limit.coerceIn(1, 30), page)
    }

    fun dailyRecommendedTracks(cookie: String, hasVipAccess: Boolean = false, limit: Int = 50): List<NeteaseTrack> {
        if (cookie.isBlank()) return emptyList()
        val response = getJson(DAILY_TRACKS_API, cookie)
        response.requireSuccess("每日推荐歌曲加载失败")
        return recommendationWindow(response.parseDailyRecommendedTracks(hasVipAccess), limit.coerceIn(1, 50), 0)
    }

    fun publicRecommendedTracks(
        cookie: String,
        page: Int = 0,
        limit: Int = 12,
        hasVipAccess: Boolean = false,
    ): List<NeteaseTrack> {
        val response = getJson("$PUBLIC_TRACKS_API?limit=30", cookie)
        response.requireSuccess("推荐歌曲加载失败")
        return recommendationWindow(response.parsePublicRecommendedTracks(hasVipAccess), limit.coerceIn(1, 30), page)
    }

    /** 登录态「推荐新歌」：result[].song 是旧格式歌曲字段（artists／album／duration），privilege 随歌曲返回。 */
    fun recommendedNewSongs(cookie: String, hasVipAccess: Boolean = false, limit: Int = 30): List<NeteaseTrack> {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val size = limit.coerceIn(1, 30)
        val response = getJson("$PUBLIC_TRACKS_API?limit=$size", cookie)
        response.requireSuccess("推荐新歌加载失败")
        return response.parsePublicRecommendedTracks(hasVipAccess).distinctBy(NeteaseTrack::remoteId).take(size)
    }

    /** 官方榜单歌曲：v6/playlist/detail 同时给 playlist.tracks（ar／al／dt）和顶层 privileges。 */
    fun chartTracks(
        playlistId: String,
        cookie: String,
        hasVipAccess: Boolean = false,
        limit: Int = 30,
    ): List<NeteaseTrack> {
        requireNumericId(playlistId, "榜单")
        val size = limit.coerceIn(1, 100)
        val response = getJson("$PLAYLIST_API?id=$playlistId&n=$size&s=0", cookie)
        response.requireSuccess("榜单歌曲加载失败")
        return response.parsePlaylistEmbeddedTracks(hasVipAccess).distinctBy(NeteaseTrack::remoteId).take(size)
    }

    /** 官方首页 block 数据；登录后由网易云按当前账号个性化。 */
    fun homepageBlocks(cookie: String, cursor: String? = null, refresh: Boolean = true): JSONObject {
        val parameters = buildList {
            add("refresh=$refresh")
            cursor?.takeIf(String::isNotBlank)?.let { add("cursor=${it.formEncoded()}") }
        }.joinToString("&")
        val response = getJson("$HOMEPAGE_BLOCK_API?$parameters", cookie)
        response.requireSuccess("首页推荐加载失败")
        return response.optJSONObject("data") ?: JSONObject()
    }

    /** 官方首页无限推荐流；首屏 block 耗尽后由该接口持续追加推荐内容。 */
    fun homepageFlow(cookie: String): JSONObject {
        val response = getJson(HOMEPAGE_FLOW_API, cookie)
        response.requireSuccess("首页推荐加载失败")
        return response.optJSONObject("data") ?: JSONObject()
    }

    /** 服务端最近播放歌曲（含其他设备），对应官方「最近播放」歌曲列表。 */
    fun recentTracks(cookie: String, limit: Int = 100, hasVipAccess: Boolean = false): List<NeteaseTrack> {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val response = getJson("$PLAY_RECORD_SONG_API?limit=${limit.coerceIn(1, 100)}", cookie)
        response.requireSuccess("最近播放加载失败")
        return response.parseRecentSongList(hasVipAccess)
    }

    /** 服务端最近播放的歌单（含其他设备），对应官方「最近播放」的歌单列表。 */
    fun recentPlaylists(cookie: String, ownerUserId: String): List<NeteaseRecentPlaylist> {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val response = getJson("$PLAY_RECORD_PLAYLIST_API?limit=100", cookie)
        response.requireSuccess("最近播放歌单加载失败")
        return response.parseRecentPlaylists(ownerUserId)
    }

    private fun likedPlaylistId(cookie: String, userId: String): Long {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(userId, "用户")
        val playlists = getJson("$USER_PLAYLIST_API?uid=${userId.formEncoded()}&offset=0&limit=50", cookie)
        playlists.requireSuccess("我喜欢的音乐加载失败")
        val values = playlists.optJSONArray("playlist")
        return (0 until (values?.length() ?: 0))
            .mapNotNull { values?.optJSONObject(it) }
            .firstOrNull { it.optInt("specialType") == 5 }
            ?.optLong("id")
            ?.takeIf { it > 0L }
            ?: throw NeteaseApiException("没有找到我喜欢的音乐")
    }

    fun likedTrackIds(cookie: String, userId: String): Set<String> {
        val detail = getJson("$PLAYLIST_API?id=${likedPlaylistId(cookie, userId)}&n=1000&s=0", cookie)
        detail.requireSuccess("我喜欢的音乐加载失败")
        return detail.optJSONObject("playlist")?.optJSONArray("trackIds")
            ?.let { ids -> buildSet { for (index in 0 until ids.length()) add("netease-${ids.optJSONObject(index)?.optLong("id")}") } }
            .orEmpty()
            .filterNotTo(linkedSetOf()) { it == "netease-0" }
    }

    fun userPlaylists(cookie: String, userId: String): List<NeteasePlaylist> {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(userId, "用户")
        val response = getJson(
            "$USER_PLAYLIST_API?uid=${userId.formEncoded()}&offset=0&limit=100",
            cookie,
        )
        response.requireSuccess("我的歌单加载失败")
        return response.parseUserPlaylists(userId)
    }

    fun setTrackLiked(cookie: String, userId: String, trackId: String, liked: Boolean) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(userId, "用户")
        requireNumericId(trackId, "歌曲")
        postEapi(
            LIKE_EAPI,
            JSONObject().put("trackId", trackId.toLong()).put("userid", userId.toLong()).put("like", liked),
            cookie,
            "我喜欢操作失败",
        )
    }

    fun changePlaylistTrack(cookie: String, playlistId: String, trackId: String, add: Boolean) {
        requireNumericId(playlistId, "歌单")
        requireNumericId(trackId, "歌曲")
        fun request(trackIds: JSONArray) = postEapi(
            "https://interface.music.163.com/eapi/playlist/manipulate/tracks",
            JSONObject().put("op", if (add) "add" else "del")
                .put("pid", playlistId).put("trackIds", trackIds.toString()).put("imme", "true"),
            cookie,
            "网易云歌单歌曲操作失败",
        )
        try {
            request(JSONArray().put(trackId.toLong()))
        } catch (error: NeteaseApiException) {
            if (error.apiCode != 512) throw error
            // 接口返回 512 时把 trackId 传两遍重试一次（开源方案的已知兼容写法）
            request(JSONArray().put(trackId.toLong()).put(trackId.toLong()))
        }
    }

    suspend fun playlistDetail(id: String, cookie: String, hasVipAccess: Boolean = false): NeteasePlaylist {
        requireNumericId(id, "歌单")
        var shell = NeteasePlaylist("netease-$id", NeteaseOrigin.NETEASE, "", "", "", 0, 0, 0, "", emptyList())
        return collectPlaylistTrackPages { playlistPage(shell, cookie, hasVipAccess, it).also { page -> shell = page.playlist } }
    }

    fun playlistPage(playlist: NeteasePlaylist, cookie: String, hasVipAccess: Boolean, cursor: NeteaseTrackCursor?): NeteaseTrackPage =
        NeteasePlaylistPaging(::getJson, ::songDetails).page(playlist, cookie, hasVipAccess, cursor)

    fun playlistTrackIds(id: String, cookie: String): Set<String> {
        requireNumericId(id, "歌单")
        val response = getJson("$PLAYLIST_API?id=${id.formEncoded()}&n=0&s=0", cookie)
        response.requireSuccess("歌单成员加载失败")
        return response.parsePlaylistShell().second.mapTo(hashSetOf()) { "netease-$it" }
    }

    fun playbackSource(trackId: String, cookie: String, quality: NeteaseQuality): NeteasePlaybackAddress {
        requireNumericId(trackId, "歌曲")
        var accountFailure: Exception? = null
        val targetBitrate = neteaseQualityBitrate(quality)

        // 备选实现：网易云新版 EAPI (/v1) 接口，若未来网易云正式摈弃旧接口可快速取消注释切回
        /*
        if (cookie.isNotBlank()) {
            val payload = JSONObject()
                .put("ids", JSONArray().put(trackId.toLong()))
                .put("level", quality.providerLevel)
                .put("encodeType", if (quality >= NeteaseQuality.LOSSLESS) "flac" else "aac")
            try { return postEapi(PLAYBACK_EAPI, payload, cookie, "播放地址获取失败").toPlaybackSource(quality) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { accountFailure = error }
        }
        */

        // 当前主力实现：网易云标准码率梯队通道（128k/320k/350k/999k），精准区分 16位普通FLAC 与 24位HiRes
        if (cookie.isNotBlank()) {
            val payload = JSONObject()
                .put("ids", JSONArray().put(trackId.toLong()))
                .put("br", targetBitrate)
            try { return postEapi(PLAYBACK_LEGACY_EAPI, payload, cookie, "播放地址获取失败").toPlaybackSource(quality) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { accountFailure = error }
        }
        if (quality > NeteaseQuality.EXHIGH) throw (accountFailure ?: NeteaseProtocolException("当前账号无法播放${quality.label}"))
        val ids = JSONArray().put(trackId.toLong()).toString().formEncoded()
        val response = getJson("$PLAYBACK_API?ids=$ids&br=$targetBitrate", cookie)
        response.requireSuccess("播放地址获取失败")
        return try { response.toPlaybackSource(quality) }
        catch (error: NeteaseProtocolException) {
            // 带账号请求失败了，即使匿名接口也没拿到播放地址，也不能算账号没权限，优先把账号接口的错抛出去
            throw (accountFailure ?: error)
        }
    }

    fun lyrics(trackId: String, cookie: String): List<NeteaseLyricLine> {
        requireNumericId(trackId, "歌曲")
        var richUnavailable = false
        return lyricRequests.load(trackId, cookie, { richUnavailable }) { loadNeteaseLyrics(
            rich = {
                val payload = JSONObject().put("id", trackId.toLong()).put("cp", false)
                    .put("lv", 0).put("tv", 0).put("rv", 0).put("kv", 0)
                    .put("yv", 0).put("ytv", 0).put("yrv", 0)
                postEapi(LYRIC_EAPI, payload, cookie, "逐字歌词加载失败")
            },
            legacy = {
                getJson("$LYRIC_API?id=${trackId.formEncoded()}&lv=-1&tv=-1&rv=-1&yv=-1", cookie)
                    .also { it.requireSuccess("歌词加载失败") }
            },
            richUnavailable = { richUnavailable = true },
        ) }
    }

    internal fun songDetails(ids: List<String>, cookie: String, hasVipAccess: Boolean): List<NeteaseTrack> {
        if (ids.isEmpty()) return emptyList()
        val idArray = JSONArray().also { array -> ids.forEach { array.put(it.toLong()) } }
        val response = getJson("$DETAIL_API?ids=${idArray.toString().formEncoded()}", cookie)
        response.requireSuccess("歌曲详情加载失败")
        return response.parseSongDetails(hasVipAccess)
    }

    /** 云搜索转发：type 1 歌曲、10 专辑、100 歌手、1000 歌单。 */
    fun cloudSearch(query: String, cookie: String, type: Int, offset: Int, limit: Int): JSONObject {
        val normalized = query.trim()
        if (normalized.isBlank()) return JSONObject().put("code", 200).put("result", JSONObject())
        val forward = JSONObject()
            .put("method", "POST")
            .put("url", "http://music.163.com/api/cloudsearch/pc")
            .put("params", JSONObject().put("s", normalized).put("type", type).put("offset", offset.coerceAtLeast(0)).put("limit", limit.coerceIn(1, 100)))
        val response = searchWithFallback(primary = {
            postForm(SEARCH_API, mapOf("eparams" to NeteaseCrypto.encryptLinux(forward.toString())), cookie).body
                .also { it.requireSuccess("搜索失败") }
        }, direct = {
            postForm("https://music.163.com/api/cloudsearch/pc", mapOf(
                "s" to normalized, "type" to type.toString(), "offset" to offset.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, 100).toString()
            ), cookie).body.also { it.requireSuccess("搜索失败") }
        })
        return response
    }

    /** 搜索建议，结果混排歌曲、歌手和歌单名称。 */
    fun searchSuggestions(query: String, cookie: String): List<String> {
        val normalized = query.trim()
        if (normalized.isBlank()) return emptyList()
        val response = postForm(SEARCH_SUGGEST_API, mapOf("s" to normalized, "limit" to "10"), cookie).body
        if (response.optInt("code", -1) != 200) return emptyList()
        val result = response.optJSONObject("result") ?: return emptyList()
        val names = ArrayList<String>()
        listOf("songs", "artists", "playlists").forEach { key ->
            val array = result.optJSONArray(key) ?: return@forEach
            for (index in 0 until array.length()) {
                val name = array.optJSONObject(index)?.optString("name").orEmpty().trim()
                if (name.isNotBlank() && name !in names) names += name
            }
        }
        return names.take(10)
    }

    fun artistDetail(id: String, cookie: String): JSONObject {
        requireNumericId(id, "歌手")
        val response = getJson("$ARTIST_API/$id", cookie)
        response.requireSuccess("歌手信息加载失败")
        return response
    }

    fun artistSongs(id: String, cookie: String, order: String, offset: Int, limit: Int): JSONObject {
        requireNumericId(id, "歌手")
        val response = getJson(
            "$ARTIST_SONGS_API?id=${id.formEncoded()}&offset=$offset&limit=$limit&order=${order.formEncoded()}&private_cloud=true&work_type=1",
            cookie,
        )
        response.requireSuccess("歌手歌曲加载失败")
        return response
    }

    fun artistAlbums(id: String, cookie: String, offset: Int, limit: Int): JSONObject {
        requireNumericId(id, "歌手")
        val response = getJson("$ARTIST_ALBUMS_API/$id?limit=$limit&offset=$offset&total=true", cookie)
        response.requireSuccess("歌手专辑加载失败")
        return response
    }

    fun albumDetail(id: String, cookie: String): JSONObject {
        requireNumericId(id, "专辑")
        val response = getJson("$ALBUM_API/$id", cookie)
        response.requireSuccess("专辑加载失败")
        return response
    }

    fun subscribedAlbums(cookie: String, offset: Int, limit: Int): JSONObject {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val response = getJson("$ALBUM_SUBLIST_API?limit=$limit&offset=$offset&total=true", cookie)
        response.requireSuccess("收藏专辑加载失败")
        return response
    }

    fun setAlbumSubscribed(cookie: String, albumId: String, subscribe: Boolean) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(albumId, "专辑")
        val body = postForm(ALBUM_SUB_API, mapOf("id" to albumId, "t" to if (subscribe) "1" else "2"), cookie).body
        body.requireSuccess("专辑收藏操作失败")
    }
    fun setPlaylistSubscribed(cookie: String, playlistId: String, subscribe: Boolean) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(playlistId, "歌单")
        val body = postForm(PLAYLIST_SUBSCRIBE_API, mapOf("id" to playlistId, "t" to if (subscribe) "1" else "2"), cookie).body
        body.requireSuccess("歌单收藏操作失败")
    }

    fun createPlaylist(cookie: String, name: String): JSONObject {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val body = postForm(PLAYLIST_CREATE_API, mapOf("name" to name), cookie).body
        body.requireSuccess("创建歌单失败")
        return body
    }

    fun updatePlaylist(cookie: String, playlistId: String, name: String, description: String): JSONObject {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(playlistId, "歌单")
        // 普通 /api/playlist/update 已下线，改用官方客户端同款 EAPI 通道
        return postEapi(PLAYLIST_UPDATE_EAPI,
            JSONObject().put("id", playlistId.toLong()).put("name", name).put("desc", description), cookie, "编辑歌单失败")
    }

    fun deletePlaylist(cookie: String, playlistId: String) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(playlistId, "歌单")
        val body = postForm(PLAYLIST_REMOVE_API, mapOf("ids" to "[$playlistId]"), cookie).body
        body.requireSuccess("删除歌单失败")
    }

    fun similarSongs(id: String, cookie: String, offset: Int, limit: Int): JSONObject {
        requireNumericId(id, "歌曲")
        val response = getJson("$SIMI_SONG_API?songid=${id.formEncoded()}&offset=$offset&limit=$limit", cookie)
        response.requireSuccess("相似歌曲加载失败")
        return response
    }

    fun personalFm(cookie: String): JSONObject {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val response = getJson(PERSONAL_FM_API, cookie)
        response.requireSuccess("私人 FM 加载失败")
        return response
    }

    /** 心动模式要用的红心歌单和歌曲编号；编号列表总是完整的，不必连歌曲详情一起取。 */
    fun likedSongs(cookie: String, userId: String): NeteaseLikedSongs {
        val playlistId = likedPlaylistId(cookie, userId)
        val detail = getJson("$PLAYLIST_API?id=$playlistId&n=1&s=0", cookie)
        detail.requireSuccess("我喜欢的音乐加载失败")
        val ids = detail.optJSONObject("playlist")?.optJSONArray("trackIds")
        return NeteaseLikedSongs(userId, playlistId, (0 until (ids?.length() ?: 0))
            .mapNotNull { ids?.optJSONObject(it)?.optLong("id")?.takeIf { id -> id > 0L }?.toString() })
    }

    /** 心动模式：以一首歌和红心歌单为依据，返回红心歌与相似推荐穿插的一批歌曲。 */
    fun heartMode(cookie: String, seedId: String, playlistId: Long): JSONObject {
        requireNumericId(seedId, "歌曲")
        return postEapi(HEART_MODE_EAPI, JSONObject().put("songId", seedId.toLong()).put("type", "fromPlayOne")
            .put("playlistId", playlistId).put("startMusicId", seedId.toLong()).put("count", 1), cookie, "心动模式加载失败")
    }

    fun trashFmTrack(cookie: String, trackId: String, alg: String) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        requireNumericId(trackId, "歌曲")
        // 普通 /api/song/fm_trash 已下线，改用官方客户端同款 EAPI 通道
        postEapi(FM_TRASH_EAPI, JSONObject().put("id", trackId.toLong())
            .put("alg", alg.ifBlank { "itembased" }).put("time", "3"), cookie, "私人 FM 操作失败")
    }

    /** 听歌打卡（开始）：让歌曲进入服务端「最近播放」。 */
    fun scrobbleStart(cookie: String, trackId: String, playlistId: Long = 0L) {
        val id = trackId.toLongOrNull() ?: throw NeteaseApiException("歌曲 ID 无效")
        postScrobble(cookie, "startplay", neteaseStartPlayBody(id, playlistId))
    }

    /** 听歌打卡（结束）：带上本会话实际收听秒数，计入「听歌排行」和听歌时长。 */
    fun scrobblePlay(cookie: String, trackId: String, seconds: Long, end: String, playlistId: Long = 0L) {
        val id = trackId.toLongOrNull() ?: throw NeteaseApiException("歌曲 ID 无效")
        postScrobble(cookie, "play", neteasePlayBody(id, seconds, end, playlistId))
    }

    // 打卡日志只有 clientlog 域名的 eapi 通道入账，且必须带 macOS 客户端身份，否则会被服务端静默丢弃。
    private fun postScrobble(cookie: String, action: String, body: JSONObject) {
        if (cookie.isBlank()) throw NeteaseApiException("请先登录网易云音乐", 301)
        val params = NeteaseCrypto.encryptEapi(SCROBBLE_EAPI, neteaseScrobblePayload(action, body))
        val response = postForm(SCROBBLE_EAPI, mapOf("params" to params),
            mergeCookies(cookie, SCROBBLE_CLIENT_IDENTITY),
            headers = mapOf("User-Agent" to NETEASE_OSX_USER_AGENT)).body
        response.requireSuccess("听歌记录上报失败")
    }

    private fun postEapi(url: String, payload: JSONObject, cookie: String, fallback: String): JSONObject {
        payload.put("header", neteaseRequestHeader(cookie, deviceId()))
        val params = NeteaseCrypto.encryptEapi(url, payload.toString())
        val response = postForm(url, mapOf("params" to params), cookie,
            headers = mapOf("User-Agent" to NETEASE_PC_USER_AGENT)).body
        response.requireSuccess(fallback)
        return response
    }

    private fun postForm(
        url: String,
        values: Map<String, String>,
        cookie: String = "",
        headers: Map<String, String> = emptyMap(),
        decryptMobileResponse: Boolean = false,
    ): HttpResult {
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 12_000
            connection.readTimeout = 25_000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Referer", "https://music.163.com/")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 MusicOne/0.1")
            if (cookie.isNotBlank()) connection.setRequestProperty("Cookie", cookie)
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            val encoded = values.entries.joinToString("&") { (key, value) -> "${key.formEncoded()}=${value.formEncoded()}" }
            connection.outputStream.use { it.write(encoded.toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            val rawBody = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.use { it.readBytes() }
                ?: ByteArray(0)
            val text = if (decryptMobileResponse && rawBody.isNotEmpty()) NeteaseCrypto.decryptMobileEapi(rawBody) else rawBody.toString(Charsets.UTF_8)
            val body = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (status !in 200..299) throw NeteaseApiException(body.apiMessage().ifBlank { "网易云请求失败（$status）" }, status)
            return HttpResult(body, responseCookies(connection))
        } finally {
            connection.disconnect()
        }
    }

    private fun getJson(url: String, cookie: String = ""): JSONObject = getHttpResult(url, cookie).body

    private fun getHttpResult(url: String, cookie: String = ""): HttpResult {
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 12_000
            connection.readTimeout = 25_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Referer", "https://music.163.com/")
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 MusicOne/0.1")
            if (cookie.isNotBlank()) connection.setRequestProperty("Cookie", cookie)
            val status = connection.responseCode
            val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(StandardCharsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            val body = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (status !in 200..299) throw NeteaseApiException(body.apiMessage().ifBlank { "网易云请求失败（$status）" }, status)
            return HttpResult(body, responseCookies(connection))
        } finally {
            connection.disconnect()
        }
    }

    private fun normalizePhone(phone: String, countryCode: String): Pair<String, String> {
        val normalizedPhone = phone.trim()
        val normalizedCountryCode = countryCode.trim().removePrefix("+").ifBlank { "86" }
        if (normalizedPhone.length !in 6..20 || normalizedPhone.any { !it.isDigit() }) {
            throw NeteaseApiException("请输入正确的手机号码")
        }
        if (normalizedCountryCode.length !in 1..4 || normalizedCountryCode.any { !it.isDigit() }) {
            throw NeteaseApiException("请输入正确的国家或地区代码")
        }
        return normalizedPhone to normalizedCountryCode
    }

    private fun requireNumericId(id: String, label: String) {
        if (id.isBlank() || id.any { !it.isDigit() }) throw NeteaseApiException("$label ID 无效")
    }

    private data class HttpResult(val body: JSONObject, val cookie: String)

    companion object {
        private val fallbackDeviceId = java.util.UUID.randomUUID().toString()
        private const val SEARCH_API = "https://music.163.com/api/linux/forward"
        private const val ACCOUNT_API = "https://music.163.com/api/nuser/account/get"
        private const val USER_DETAIL_API = "https://music.163.com/api/v1/user/detail"
        private const val QR_KEY_API = "https://interface.music.163.com/api/login/qrcode/unikey"
        private const val QR_CHECK_API = "https://interface.music.163.com/api/login/qrcode/client/login"
        private const val QR_LOGIN_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36 NeteaseMusicDesktop/3.0.18.203152"
        private const val RECOMMENDED_API = "https://music.163.com/api/personalized/playlist"
        private const val DAILY_TRACKS_API = "https://music.163.com/api/v3/discovery/recommend/songs"
        private const val PUBLIC_TRACKS_API = "https://music.163.com/api/personalized/newsong"
        private const val HOMEPAGE_BLOCK_API = "https://music.163.com/api/homepage/block/page"
        private const val HOMEPAGE_FLOW_API = "https://music.163.com/api/homepage/block/page/unlimited/flow"
        private const val PLAY_RECORD_SONG_API = "https://music.163.com/api/play-record/song/list"
        private const val PLAY_RECORD_PLAYLIST_API = "https://music.163.com/api/play-record/playlist/list"
        private const val USER_PLAYLIST_API = "https://music.163.com/api/user/playlist"
        private const val PLAYLIST_API = "https://music.163.com/api/v6/playlist/detail"
        private const val DETAIL_API = "https://music.163.com/api/song/detail"
        private const val PLAYBACK_API = "https://music.163.com/api/song/enhance/player/url"
        private const val PLAYBACK_LEGACY_EAPI = "https://interface.music.163.com/eapi/song/enhance/player/url"
        private const val PLAYBACK_EAPI = "https://interface3.music.163.com/eapi/song/enhance/player/url/v1"
        private const val LIKE_EAPI = "https://interface3.music.163.com/eapi/song/like"
        private const val LYRIC_API = "https://music.163.com/api/song/lyric"
        private const val LYRIC_EAPI = "https://interfacepc.music.163.com/eapi/song/lyric/v1"
        private const val SEARCH_SUGGEST_API = "https://music.163.com/api/search/suggest/web"
        private const val ARTIST_API = "https://music.163.com/api/artist"
        private const val ARTIST_SONGS_API = "https://music.163.com/api/v1/artist/songs"
        private const val ARTIST_ALBUMS_API = "https://music.163.com/api/artist/albums"
        private const val ALBUM_API = "https://music.163.com/api/v1/album"
        private const val ALBUM_SUBLIST_API = "https://music.163.com/api/album/sublist"
        private const val PLAYLIST_SUBSCRIBE_API = "https://music.163.com/api/playlist/subscribe"
        private const val ALBUM_SUB_API = "https://music.163.com/api/album/sub"
        private const val PLAYLIST_CREATE_API = "https://music.163.com/api/playlist/create"
        private const val PLAYLIST_UPDATE_EAPI = "https://interface.music.163.com/eapi/playlist/update"
        private const val PLAYLIST_REMOVE_API = "https://music.163.com/api/playlist/remove"
        private const val SIMI_SONG_API = "https://music.163.com/api/v1/discovery/simiSong"
        private const val PERSONAL_FM_API = "https://music.163.com/api/v1/radio/get"
        private const val HEART_MODE_EAPI = "https://interface.music.163.com/eapi/playmode/intelligence/list"
        private const val FM_TRASH_EAPI = "https://interface.music.163.com/eapi/song/fm_trash"
        private const val SCROBBLE_EAPI = "https://clientlog.music.163.com/eapi/feedback/weblog"
        private const val SCROBBLE_CLIENT_IDENTITY = "os=osx; appver=3.1.14; osver=27.2.1; channel=netease"
        private const val NETEASE_OSX_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 NeteaseMusicDesktop/3.1.14.3459"
    }
}

internal fun qrLoginStatus(code: Int): NeteaseQrLoginStatus? = when (code) {
    800 -> NeteaseQrLoginStatus.EXPIRED
    801 -> NeteaseQrLoginStatus.WAITING_SCAN
    802 -> NeteaseQrLoginStatus.WAITING_CONFIRM
    803 -> NeteaseQrLoginStatus.SUCCESS
    else -> null
}

internal fun <T> recommendationWindow(items: List<T>, limit: Int, page: Int): List<T> {
    if (items.isEmpty()) return emptyList()
    val size = minOf(limit.coerceAtLeast(1), items.size)
    val stride = if (items.size > size) size else maxOf(1, size / 2)
    val start = Math.floorMod(page, items.size) * stride % items.size
    return List(size) { index -> items[(start + index) % items.size] }
}

internal fun String.formEncoded(): String = URLEncoder.encode(this, StandardCharsets.UTF_8.name())

private fun JSONObject.toPlaybackSource(requestedQuality: NeteaseQuality): NeteasePlaybackAddress {
    requireSuccess("播放地址获取失败")
    val value = optJSONArray("data")?.optJSONObject(0)
        ?: throw NeteaseApiException("播放地址响应缺少歌曲数据")
    return neteasePlaybackSource(value, requestedQuality)
}

internal fun JSONObject.requireSuccess(fallback: String) {
    val code = optInt("code", -1)
    if (code != 200) {
        val message = apiMessage().ifBlank { if (code > 0) "$fallback（$code）" else fallback }
        throw NeteaseApiException(message, code.takeIf { it > 0 })
    }
}

private fun JSONObject.apiMessage(): String = optString("message").ifBlank { optString("msg") }

internal fun JSONObject.throwIfNeteaseSecurityVerificationRequired(cookie: String) {
    val code = optInt("code", -1)
    val message = apiMessage()
    val challengeMessage = message.contains("安全风险") || message.contains("行为验证") ||
        message.contains("安全验证") || message.contains("风控")
    val containers = listOf(this, optJSONObject("data"), optJSONObject("result"), optJSONObject("loginExtData")).filterNotNull()
    val hasChallenge = containers.any { it.optString("redirectUrl").isNotBlank() || it.optString("checkToken").isNotBlank() }
    if (code == 200 || code !in setOf(702, 8810, 8820, 8821, 8830, 8860, 10001, 10002, 10003, 10004) && !challengeMessage && !hasChallenge) return
    val url = containers.firstNotNullOfOrNull { value ->
        listOf("securityURL", "securityUrl", "redirectUrl", "verifyUrl", "captchaUrl", "url")
            .firstNotNullOfOrNull { key -> value.optString(key).takeIf { it.startsWith("http") } }
    }.orEmpty().ifBlank { "https://music.163.com/m/login" }
    throw NeteaseSecurityVerificationRequired(
        NeteaseSecurityChallenge(
            source = NeteaseOrigin.NETEASE,
            kind = NeteaseSecurityVerificationKind.WEB,
            title = "网易云音乐安全验证",
            message = "请在页面中完成账号或行为验证",
            url = url,
            credentialSeed = cookie,
        ),
    )
}

private fun responseCookies(connection: HttpURLConnection): String {
    val values = connection.headerFields.entries
        .filter { (name, _) -> name?.equals("Set-Cookie", ignoreCase = true) == true }
        .flatMap { it.value.orEmpty() }
        .map { it.substringBefore(';') }
    return mergeCookies(*values.toTypedArray())
}

internal fun mergeCookies(vararg values: String): String {
    val ignored = setOf("path", "domain", "expires", "max-age", "secure", "httponly", "samesite")
    val cookies = linkedMapOf<String, String>()
    values.forEach { value ->
        value.split(';').forEach { part ->
            val pair = part.trim().split('=', limit = 2)
            val name = pair.firstOrNull().orEmpty().trim()
            if (pair.size == 2 && name.isNotBlank() && name.lowercase() !in ignored) cookies[name] = pair[1].trim()
        }
    }
    return cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" }
}

// 转发入口拒绝请求时，使用相同账号和分页参数直接请求搜索服务。
internal inline fun <T> searchWithFallback(primary: () -> T, direct: () -> T): T =
    try { primary() } catch (error: NeteaseApiException) {
        if (error.apiCode != 403) throw error
        direct()
    }

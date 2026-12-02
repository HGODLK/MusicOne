package com.musicone.source.kugou

import org.json.JSONObject

internal data class KugouSongAuthorization(
    val auth: String,
    val openTime: String,
)

internal data class KugouAuthTrackerResult(
    val response: JSONObject,
    val playUrl: String,
    val responseHash: String,
    val bitRate: Int,
    val format: String,
    val isFreePart: Boolean,
)

/**
 * 酷狗概念版三步授权取源客户端：
 * 1. GET /v1/user_verify?module_id=51 (x-router: trackercdngz.kugou.com) -> 账号级 auth（仅内存缓存）
 * 2. GET /v1/authorization (x-router: trackercdngz.kugou.com, clientver=11561) -> 单曲 auth + open_time（35007 自动重拉步骤 1）
 * 3. GET /tracker/v5/url (无 x-router, version=11430, clientver=11561, need_ogg=1) -> 播放链接
 */
internal class KugouAuthPlaybackClient(
    private val get: (String, String, Map<String, String>) -> PlatformHttpResponse = { url, cookie, headers ->
        PlatformHttp.get(
            url = url,
            cookie = cookie,
            headers = headers,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 15_000,
        )
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1_000L },
) {
    private data class CachedUserAuth(
        val cacheKey: String,
        val auth: String,
        val fetchedAtSec: Long,
    )

    private val authLock = Any()
    @Volatile private var cachedUserAuth: CachedUserAuth? = null

    fun clear() {
        synchronized(authLock) { cachedUserAuth = null }
    }

    fun requestTrackerUrl(
        track: MusicTrack,
        hash: String,
        cookie: String,
        quality: AudioQuality,
        ppageId: String = DEFAULT_PPAGE_ID,
    ): KugouAuthTrackerResult {
        val session = cookie.requiredKugouSession()
        val credentials = cookie.cookieValues()
        val lowerHash = hash.lowercase()
        val albumAudioId = track.catalogId.takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: "0"
        val albumId = track.mediaId.takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: "0"
        val songAuth = authorizeSong(session, lowerHash, albumAudioId)
        val clientTime = clockSeconds().toString()
        val mtype = credentials["m_type"]?.toIntOrNull()?.takeIf { it >= 0 }?.toString() ?: "0"
        val params = linkedMapOf(
            "dfid" to session.dfid,
            "mid" to session.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to AUTH_CLIENT_VERSION,
            "clienttime" to clientTime,
            "token" to session.token,
            "userid" to session.userId,
            "album_id" to albumId,
            "area_code" to "1",
            "module" to "",
            "hash" to lowerHash,
            "need_m" to "0",
            "ssa_flag" to "is_fromtrack",
            "version" to TRACKER_VERSION,
            "open_time" to songAuth.openTime,
            "ptype" to "0",
            "need_ogg" to "1",
            "page_id" to CONCEPT_PAGE_ID,
            "auth" to songAuth.auth,
            "mtype" to mtype,
            "quality" to quality.kugouQuality(),
            "album_audio_id" to albumAudioId,
            "behavior" to "play",
            "pid" to CONCEPT_PID,
            "module_id" to MODULE_ID,
            "cmd" to "26",
            "ppage_id" to ppageId,
            "pidversion" to CONCEPT_PID_VERSION,
            "cdnBackup" to "1",
            "key" to KugouProtocol.trackerKey(lowerHash, session.mid, session.userId),
        ).apply {
            credentials["vip_type"]?.toIntOrNull()?.takeIf { it > 0 }?.let { put("vipType", it.toString()) }
        }
        val url = KugouProtocol.signedAndroidUrl(TRACKER_AUTH_URL_API, params, "")
        // 路径已带 /tracker/ 服务前缀，不能再叠加 x-router。
        val httpResponse = get(url, cookie, kugouAndroidHeaders(params, router = null))
        checkSsaRiskHeader(httpResponse)
        val response = JSONObject(httpResponse.text)
        runCatching {
            android.util.Log.i(
                "KugouPlayback",
                "stage=auth_v5_raw quality=${quality.name} status=${response.optInt("status", -1)} " +
                    "code=${response.optInt("error_code", response.optInt("errcode", 0))} " +
                    "ext=${response.optString("extName")} free=${response.optInt("is_free_part", 0)} " +
                    "hasUrl=${response.pickKugouUrl().isNotBlank()}",
            )
        }
        response.requireKugouPlaybackResponse()
        val item = response.kugouPrivilegeItem(quality.kugouQuality())
            ?: response.optJSONObject("data")
            ?: response
        val data = item.optJSONObject("info") ?: item
        val format = data.optString("fileType").ifBlank { data.optString("extName") }
            .ifBlank { data.optString("extname") }.ifBlank { item.optString("extname") }
            .ifBlank { response.optString("extName") }
        // 酷狗上游偶发返回 mp4 异常资源，直接拒绝让上层顺延尝试下一档。
        if (format.equals("mp4", ignoreCase = true)) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.URL_REJECTED, "酷狗音乐返回了不兼容的 MP4 音频封装")
        }
        val playUrl = data.pickKugouUrl().ifBlank { item.pickKugouUrl() }.ifBlank { response.pickKugouUrl() }
        if (playUrl.isBlank()) throw kugouMissingPlaybackUrl(response, "当前账号无法播放${quality.label}")
        val resolvedFormat = format.ifBlank { playUrl.substringBefore('?').substringAfterLast('.', "audio") }
        val bitRate = normalizedKugouBitrate(
            data.optInt(
                "bitRate",
                data.optInt("bitrate", item.optInt("bitRate", item.optInt("bitrate", response.optInt("bitRate", 0)))),
            ),
        )
        val responseHash = listOf("hash", "fileHash", "file_hash", "FileHash")
            .firstNotNullOfOrNull { name ->
                data.optString(name).takeIf(String::isNotBlank)
                    ?: response.optString(name).takeIf(String::isNotBlank)
            }.orEmpty()
        val isFreePart = data.optInt("is_free_part", response.optInt("is_free_part", 0)) == 1
        return KugouAuthTrackerResult(
            response = response,
            playUrl = playUrl,
            responseHash = responseHash,
            bitRate = bitRate,
            format = resolvedFormat,
            isFreePart = isFreePart,
        )
    }

    internal fun obtainUserAuthorization(session: KugouSession, forceRefresh: Boolean = false): String {
        val key = "${session.userId}:${session.token.hashCode()}:${session.dfid}"
        val now = clockSeconds()
        if (!forceRefresh) {
            synchronized(authLock) {
                cachedUserAuth?.takeIf { it.cacheKey == key && now - it.fetchedAtSec in 0 until USER_AUTH_TTL_SEC }
                    ?.auth?.let { return it }
            }
        }
        val params = linkedMapOf(
            "dfid" to session.dfid,
            "mid" to session.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to KugouProtocol.clientVersion,
            "clienttime" to now.toString(),
            "token" to session.token,
            "userid" to session.userId,
            "module_id" to MODULE_ID,
        )
        val url = KugouProtocol.signedAndroidUrl(USER_VERIFY_API, params, "")
        val httpResponse = get(url, session.cookie, kugouAndroidHeaders(params, router = AUTH_ROUTER))
        checkSsaRiskHeader(httpResponse)
        val response = JSONObject(httpResponse.text)
        val status = response.optInt("status", 0)
        val code = response.optInt("error_code", response.optInt("errcode", 0))
        if (status != 1 || code != 0) {
            throw kugouPlaybackApiError(response, "获取酷狗播放授权失败")
        }
        val auth = response.optJSONObject("data")?.optString("auth")?.trim().orEmpty()
        if (auth.isBlank()) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.SERVER_NO_URL, "酷狗未返回有效播放授权")
        }
        synchronized(authLock) {
            cachedUserAuth = CachedUserAuth(key, auth, now)
        }
        return auth
    }

    internal fun authorizeSong(
        session: KugouSession,
        lowerHash: String,
        albumAudioId: String,
    ): KugouSongAuthorization {
        val firstAuth = obtainUserAuthorization(session, forceRefresh = false)
        return try {
            requestSongAuthorization(session, lowerHash, albumAudioId, firstAuth)
        } catch (expiredAuth: KugouUserAuthStaleException) {
            // 对齐概念版 5.2.9 FreeListenProtocol：35007 表示账号级授权失效，立即刷新一次再重试。
            val refreshed = obtainUserAuthorization(session, forceRefresh = true)
            requestSongAuthorization(session, lowerHash, albumAudioId, refreshed)
        }
    }

    private fun requestSongAuthorization(
        session: KugouSession,
        lowerHash: String,
        albumAudioId: String,
        userAuthorization: String,
    ): KugouSongAuthorization {
        val now = clockSeconds()
        val params = linkedMapOf(
            "dfid" to session.dfid,
            "mid" to session.mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to AUTH_CLIENT_VERSION,
            "clienttime" to now.toString(),
            "token" to session.token,
            "userid" to session.userId,
            "authorization" to userAuthorization,
            "module_id" to MODULE_ID,
            "album_audio_id" to albumAudioId,
            "hash" to lowerHash,
        )
        val url = KugouProtocol.signedAndroidUrl(SONG_AUTHORIZATION_API, params, "")
        val httpResponse = get(url, session.cookie, kugouAndroidHeaders(params, router = AUTH_ROUTER))
        checkSsaRiskHeader(httpResponse)
        val response = JSONObject(httpResponse.text)
        val status = response.optInt("status", 0)
        val code = response.optInt("error_code", response.optInt("errcode", 0))
        if (status != 1 || code != 0) {
            if (code == ERROR_USER_AUTH_STALE) {
                clear()
                throw KugouUserAuthStaleException()
            }
            throw kugouPlaybackApiError(response, "获取酷狗歌曲授权失败")
        }
        val data = response.optJSONObject("data")
            ?: throw KugouPlaybackFailure(KugouPlaybackFailureReason.SERVER_NO_URL, "酷狗歌曲授权缺少数据")
        val auth = data.optString("auth").trim()
        val openTime = data.opt("open_time")?.toString()?.trim().orEmpty().ifBlank { "0" }
        if (auth.isBlank()) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.SERVER_NO_URL, "酷狗未返回歌曲播放授权")
        }
        return KugouSongAuthorization(auth, openTime)
    }

    private fun checkSsaRiskHeader(response: PlatformHttpResponse) {
        val ssaCode = response.headers.entries
            .firstOrNull { it.key.equals("ssa-code", ignoreCase = true) }
            ?.value?.firstOrNull()?.trim().orEmpty()
        if (ssaCode.isNotBlank()) {
            throw KugouPlaybackBlocked(
                message = "酷狗音乐需要账号安全验证，请在官方客户端完成后重试",
                code = 20_028,
                sessionExpired = false,
            )
        }
    }

    private class KugouUserAuthStaleException : Exception()

    companion object {
        private const val USER_VERIFY_API = "https://gateway.kugou.com/v1/user_verify"
        private const val SONG_AUTHORIZATION_API = "https://gateway.kugou.com/v1/authorization"
        private const val TRACKER_AUTH_URL_API = "https://gateway.kugou.com/tracker/v5/url"
        private const val AUTH_ROUTER = "trackercdngz.kugou.com"
        private const val MODULE_ID = "51"
        private const val AUTH_CLIENT_VERSION = "11561"
        private const val TRACKER_VERSION = "11430"
        private const val CONCEPT_PID = "411"
        private const val CONCEPT_PID_VERSION = "3001"
        private const val CONCEPT_PAGE_ID = "967177915"
        private const val DEFAULT_PPAGE_ID = "356753938,823673182,967485191"
        private const val USER_AUTH_TTL_SEC = 10 * 60L
        private const val ERROR_USER_AUTH_STALE = 35_007
    }
}

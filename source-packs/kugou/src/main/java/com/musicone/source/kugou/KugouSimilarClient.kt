package com.musicone.source.kugou

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** 酷狗单曲相似推荐客户端（对应概念版 SimilarSongsUtil 协议，经统一网关走 HTTPS 转发）。 */
internal class KugouSimilarClient(
    private val send: (String, String, String, Map<String, String>) -> JSONObject = { url, body, cookie, headers ->
        JSONObject(PlatformHttp.postJson(url, body, cookie, headers).text)
    },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val anonymousDevice by lazy { KugouProtocol.createDeviceCookie().cookieValues() }

    suspend fun similarTracks(
        seed: MusicTrack,
        cookie: String,
        vip: Boolean,
        count: Int = KUGOU_SIMILAR_REQUEST_SIZE,
    ): List<MusicTrack> = runInterruptible(Dispatchers.IO) {
        val hash = seed.qualityIds[AudioQuality.STANDARD]?.trim()?.takeIf { it.isNotBlank() }
            ?: seed.remoteId().trim()
        require(hash.isNotBlank()) { "种子歌曲缺少有效标识" }
        val values = anonymousDevice + cookie.cookieValues()
        val timeMs = clock().toString()
        val mid = values["KUGOU_API_MID"].orEmpty().ifBlank { KugouProtocol.md5(hash) }
        val userId = values["userid"].orEmpty().ifBlank { "0" }
        val filename = buildString {
            val artist = seed.artists.trim()
            val title = seed.title.trim()
            if (artist.isNotBlank() && title.isNotBlank()) append(artist).append(" - ").append(title)
            else append(title.ifBlank { artist })
        }
        val key = KugouProtocol.md5("$KUGOU_SIMILAR_APP_ID$KUGOU_SIMILAR_SIGN_SALT${KugouProtocol.clientVersion}$timeMs")
        val body = JSONObject()
            .put("appid", KUGOU_SIMILAR_APP_ID)
            .put("clientver", KugouProtocol.clientVersion)
            .put("mid", mid)
            .put("clienttime", timeMs)
            .put("key", key)
            .put("hash", hash)
            .put("filename", filename)
            .put("userid", userId)
            .put("long", count.coerceAtLeast(1).toString())
            .put("area_code", "1")
            .toString()
        val headers = mapOf(
            "x-router" to KUGOU_SIMILAR_ROUTER,
            "KG-RC" to "1",
            "KG-Rec" to "1",
        )
        val response = send(KUGOU_SIMILAR_URL, body, cookie, headers)
        response.requireKugouHomeSuccess()
        val data = response.optJSONObject("data") ?: return@runInterruptible emptyList()
        val list = data.optJSONArray("list") ?: data.optJSONArray("songs") ?: return@runInterruptible emptyList()
        val tracks = mutableListOf<MusicTrack>()
        for (index in 0 until list.length()) {
            val item = list.optJSONObject(index) ?: continue
            val track = runCatching { item.kugouHomeTrack(vip) }.getOrNull() ?: continue
            if (track.remoteId().isNotBlank()) tracks += track
        }
        tracks
    }
}

internal const val KUGOU_SIMILAR_REQUEST_SIZE = 15
private const val KUGOU_SIMILAR_APP_ID = "1100"
private const val KUGOU_SIMILAR_SIGN_SALT = "vvuo4I2CfFGZKdud2168D7Ffu5YEiFZ0"
private const val KUGOU_SIMILAR_ROUTER = "musiclib.service.kugou.com"
private const val KUGOU_SIMILAR_URL = "https://gateway.kugou.com/v2/song_recommend"

package com.musicone.source.kugou

import org.json.JSONArray
import org.json.JSONObject

/** 资源补查结果：附带上游资源是否已被移除（_errno=6 且无 relate_goods），供授权重发现流程判断。 */
internal data class KugouResourceEnrichment(
    val track: MusicTrack,
    val resourceRemoved: Boolean = false,
)

/** 补查曲目多档位 hash 与 album_audio_id（固定只传 hash 与 album_id，不传 album_audio_id 以免漏掉概念版 OGG 条目）。 */
internal class KugouPlaybackResourceClient(
    private val send: (String, String, String, Map<String, String>) -> JSONObject = { url, body, cookie, headers ->
        JSONObject(
            PlatformHttp.postJson(
                url = url,
                body = body,
                cookie = cookie,
                headers = headers,
                connectTimeoutMs = 6_000,
                readTimeoutMs = 12_000,
            ).text,
        )
    },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cache = object : LinkedHashMap<String, Pair<Long, KugouResourceEnrichment>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, KugouResourceEnrichment>>?): Boolean = size > 64
    }

    fun clear() {
        synchronized(cache) { cache.clear() }
    }

    /** 一次补查全部四档资源并短时缓存，返回补齐后的曲目与上游迁移标记。 */
    fun enrichAll(track: MusicTrack, cookie: String, forceRefresh: Boolean = false): KugouResourceEnrichment {
        val session = cookie.requiredKugouSession()
        val baseHash = (track.kugouHashFor(AudioQuality.STANDARD) ?: track.remoteId()).lowercase()
        val key = "$baseHash:${track.mediaId}:${session.userId}:${session.token.hashCode()}"
        if (!forceRefresh) {
            synchronized(cache) { cache[key] }?.takeIf { now() - it.first < RESOURCE_CACHE_TTL_MS }
                ?.second?.let { cached ->
                    return KugouResourceEnrichment(
                        track = track.copy(
                            qualityIds = track.qualityIds + cached.track.qualityIds,
                            catalogId = cached.track.catalogId.ifBlank { track.catalogId },
                            mediaId = cached.track.mediaId.ifBlank { track.mediaId },
                        ),
                        resourceRemoved = cached.resourceRemoved,
                    )
                }
        }
        val params = linkedMapOf(
            "dfid" to session.dfid, "mid" to session.mid, "uuid" to "-",
            "appid" to KugouProtocol.appId, "clientver" to KugouProtocol.clientVersion,
            "clienttime" to (now() / 1_000L).toString(),
            "token" to session.token, "userid" to session.userId,
        )
        val body = kugouAllQualitiesResourceRequest(track).toString()
        val response = send(
            KugouProtocol.signedAndroidUrl("https://gateway.kugou.com/v2/get_res_privilege/lite", params, body),
            body, cookie, kugouAndroidHeaders(params, "media.store.kugou.com"),
        )
        if (response.optInt("status", 0) != 1 || response.optInt("error_code", 0) != 0) {
            throw kugouPlaybackApiError(response, "酷狗音乐资源补查失败")
        }
        val result = response.toKugouResourceEnrichment(track)
        synchronized(cache) { cache[key] = now() to result }
        return result
    }

    fun enrich(track: MusicTrack, cookie: String, quality: AudioQuality): MusicTrack {
        val result = enrichAll(track, cookie)
        if (result.track.qualityIds[quality].isNullOrBlank()) {
            throw KugouPlaybackFailure(KugouPlaybackFailureReason.RESOURCE_MISSING, "酷狗音乐未返回目标音质资源")
        }
        return result.track
    }

    companion object {
        private const val RESOURCE_CACHE_TTL_MS = 60_000L
    }
}

internal fun kugouResourceRequest(track: MusicTrack, quality: AudioQuality): JSONObject =
    kugouResourceRequest(track, listOf(quality.kugouQuality()))

internal fun kugouAllQualitiesResourceRequest(track: MusicTrack): JSONObject =
    kugouResourceRequest(track, UPSTREAM_KUGOU_QUALITIES)

private fun kugouResourceRequest(track: MusicTrack, qualities: List<String>): JSONObject {
    val queryHash = (track.kugouHashFor(AudioQuality.STANDARD) ?: track.remoteId()).lowercase()
    return JSONObject()
        .put("appid", KugouProtocol.appId.toInt())
        .put("clientver", KugouProtocol.clientVersion.toInt())
        .put("area_code", 1).put("behavior", "play")
        .put("need_hash_offset", 1).put("relate", 1).put("support_verify", 1)
        // 此接口携带 album_audio_id 会影响标准档 OGG 资源返回，只用 hash 和 album_id 补查。
        .put("resource", JSONArray().put(JSONObject()
            .put("type", "audio").put("page_id", 0)
            .put("hash", queryHash)
            .put("album_id", track.mediaId.ifBlank { "0" })))
        .put("qualities", JSONArray(qualities))
}

internal fun JSONObject.withKugouPlaybackResource(track: MusicTrack, quality: AudioQuality): MusicTrack {
    val data = optJSONArray("data")?.optJSONObject(0) ?: optJSONObject("data")
        ?: throw KugouPlaybackFailure(KugouPlaybackFailureReason.RESOURCE_MISSING, "酷狗音乐未返回歌曲资源")
    val item = data.kugouResourceCandidates().firstOrNull { candidate ->
        candidate.kugouResourceQuality() == quality && candidate.hasValidKugouHash()
    } ?: throw KugouPlaybackFailure(KugouPlaybackFailureReason.RESOURCE_MISSING, "酷狗音乐未返回目标音质资源")
    return track.copy(
        qualityIds = track.qualityIds + (quality to item.getString("hash")),
        catalogId = data.kugouNonZeroId("album_audio_id") ?: track.catalogId,
        mediaId = data.kugouNonZeroId("album_id") ?: track.mediaId,
    )
}

/** 从一次补查响应中一次性提取各档位有效 hash（优先保留 relate_goods 中的首个有效条目，避免被占位值覆盖）。 */
internal fun JSONObject.toKugouResourceEnrichment(track: MusicTrack): KugouResourceEnrichment {
    val data = optJSONArray("data")?.optJSONObject(0) ?: optJSONObject("data")
        ?: throw KugouPlaybackFailure(KugouPlaybackFailureReason.RESOURCE_MISSING, "酷狗音乐未返回歌曲资源")
    val goods = data.optJSONArray("relate_goods")
    val resourceRemoved = data.optInt("_errno", 0) == 6 && (goods == null || goods.length() == 0)
    val discovered = linkedMapOf<AudioQuality, String>()
    // 优先解析 relate_goods（按清晰档位排列），再用顶层节点兜底。
    if (goods != null) {
        for (index in 0 until goods.length()) {
            val item = goods.optJSONObject(index) ?: continue
            val quality = item.kugouResourceQuality() ?: continue
            if (quality !in discovered && item.hasValidKugouHash()) {
                discovered[quality] = item.getString("hash")
            }
        }
    }
    data.kugouResourceQuality()?.let { quality ->
        if (quality !in discovered && data.hasValidKugouHash()) {
            discovered[quality] = data.getString("hash")
        }
    }
    val merged = track.qualityIds.toMutableMap().apply {
        discovered.forEach { (quality, hash) -> put(quality, hash) }
    }
    val enriched = track.copy(
        qualityIds = merged,
        catalogId = data.kugouNonZeroId("album_audio_id") ?: track.catalogId,
        mediaId = data.kugouNonZeroId("album_id") ?: track.mediaId,
    )
    return KugouResourceEnrichment(enriched, resourceRemoved)
}

private fun JSONObject.kugouResourceCandidates(): List<JSONObject> = buildList {
    add(this@kugouResourceCandidates)
    optJSONArray("relate_goods")?.let { goods ->
        for (index in 0 until goods.length()) goods.optJSONObject(index)?.let(::add)
    }
}

private fun JSONObject.kugouResourceQuality(): AudioQuality? =
    optString("quality").kugouQualityFromName() ?: optInt("level").kugouQualityFromLevel()

private fun JSONObject.hasValidKugouHash(): Boolean {
    val hash = optString("hash")
    return hash.isNotBlank() && hash != "null" && hash.any { char -> char != '0' }
}

private fun JSONObject.kugouNonZeroId(name: String): String? =
    opt(name)?.toString()?.takeIf { it != "0" && it != "null" && it.isNotBlank() }

// 一次传全概念版上游音质列表，确保 relate_goods 稳定返回标准 OGG 与高音质/无损条目。
private val UPSTREAM_KUGOU_QUALITIES = listOf(
    "128",
    "320",
    "flac",
    "high",
    "viper_atmos",
    "viper_tape",
    "viper_clear",
    "super",
    "multitrack",
)


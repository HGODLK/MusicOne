package com.musicone.source.kugou

import org.json.JSONObject
import org.json.JSONArray

/** 酷狗首页内容请求（优先概念版聚合推荐与单卡协议，失败时回退通用推荐接口）。 */
internal class KugouHomeClient(
    private val send: (String, String, String, Map<String, String>) -> JSONObject = { url, body, cookie, headers ->
        val response = if (headers["Content-Encoding"].equals("gzip", ignoreCase = true)) {
            PlatformHttp.postGzipJson(url, body, cookie, headers - "Content-Encoding")
        } else {
            PlatformHttp.postJson(url, body, cookie, headers)
        }
        JSONObject(response.text)
    },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val anonymousDevice by lazy { KugouProtocol.createDeviceCookie().cookieValues() }

    fun daily(cookie: String, vip: Boolean): List<MusicTrack> =
        post("/everyday_song_recommend", "everydayrec.service.kugou.com", cookie, "",
            mapOf("platform" to "ios")).kugouDailyTracks(vip)

    /** 一次拉取酷狗概念版首页多个官方歌曲货架（货架2~4），失败或不足时回退概念版单卡和旧单卡接口。 */
    fun recommendationShelves(
        cookie: String,
        vip: Boolean,
        limit: Int = KUGOU_HOME_OFFICIAL_SHELF_LIMIT,
    ): List<KugouHomeRecommendations> {
        require(limit > 0)
        val collected = mutableListOf<KugouHomeRecommendations>()
        val usedCardIds = mutableSetOf<Int>()
        val aggregated = try {
            loadYouthAggregateCards(cookie, vip, limit)
        } catch (error: PlatformApiException) {
            if (error.apiCode in KUGOU_AUTH_EXPIRED_CODES) throw error
            emptyList()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        aggregated.forEach { card ->
            if (collected.size < limit && card.tracks.isNotEmpty() && usedCardIds.add(card.cardId)) {
                collected += card
            }
        }
        if (collected.size < limit) {
            for ((cardId, _) in KUGOU_HOME_YOUTH_CARD_CANDIDATES) {
                if (collected.size >= limit) break
                if (cardId in usedCardIds) continue
                val single = try {
                    loadConceptSingleCard(cookie, vip, cardId)
                } catch (error: PlatformApiException) {
                    if (error.apiCode in KUGOU_AUTH_EXPIRED_CODES) throw error
                    null
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (single != null && single.tracks.isNotEmpty() && usedCardIds.add(cardId)) {
                    collected += single.copy(cardId = cardId)
                }
            }
        }
        if (collected.isNotEmpty()) return collected
        return listOf(loadLegacySingleCard(cookie, vip))
    }

    fun recommendations(cookie: String, vip: Boolean): KugouHomeRecommendations {
        val conceptResult = try {
            loadConceptSingleCard(cookie, vip, 3001)
        } catch (error: PlatformApiException) {
            if (error.apiCode in KUGOU_AUTH_EXPIRED_CODES) throw error
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (conceptResult != null && conceptResult.tracks.isNotEmpty()) return conceptResult
        return loadLegacySingleCard(cookie, vip)
    }

    private fun loadYouthAggregateCards(
        cookie: String,
        vip: Boolean,
        cardSize: Int,
    ): List<KugouHomeRecommendations> {
        val requests = JSONArray()
        for ((cardId, moduleName) in KUGOU_HOME_YOUTH_CARD_CANDIDATES) {
            val subBody = conceptSingleCardBody()
            val subParams = signedParams(
                cookie,
                mapOf(
                    "card_id" to cardId.toString(),
                    "area_code" to "1",
                    "platform" to "android",
                    "module_id" to "1",
                    "pagesize" to "12",
                    "ver" to "v2",
                ),
            )
            val subUrl = KugouProtocol.signedAndroidUrl(
                "https://gateway.kugou.com/youth/v1/song/single_card_recommend",
                subParams,
                subBody,
            )
            requests.put(
                JSONObject()
                    .put("url", subUrl)
                    .put("body", subBody)
                    .put("method", "POST")
                    .put("headers", "")
                    .put("module", moduleName),
            )
        }
        val plainBody = JSONObject().put("requests", requests).toString()
        val cardRank = KUGOU_HOME_YOUTH_CARD_CANDIDATES.joinToString(",") { it.first.toString() }
        val params = signedParams(
            cookie,
            mapOf(
                "card_size" to cardSize.toString(),
                "card_rank" to cardRank,
            ),
        )
        val url = KugouProtocol.signedAndroidUrl(
            "https://gateway.kugou.com/card/v1/pxy/youth_recommend",
            params,
            plainBody,
        )
        val headers = kugouAndroidHeaders(params, null) + ("Content-Encoding" to "gzip")
        val response = send(url, plainBody, cookie, headers)
        return response.kugouHomeYouthRecommendCards(vip)
    }

    private fun loadConceptSingleCard(cookie: String, vip: Boolean, cardId: Int): KugouHomeRecommendations =
        post(
            "/youth/v1/song/single_card_recommend",
            null,
            cookie,
            conceptSingleCardBody(),
            mapOf(
                "card_id" to cardId.toString(),
                "area_code" to "1",
                "platform" to "android",
                "module_id" to "1",
                "pagesize" to "12",
                "ver" to "v2",
            ),
        ).kugouHomeRecommendations(vip)

    private fun loadLegacySingleCard(cookie: String, vip: Boolean): KugouHomeRecommendations {
        val values = identity(cookie)
        val timeMs = clock()
        val userId = values["userid"]?.toLongOrNull() ?: 0L
        val mid = values["KUGOU_API_MID"].orEmpty()
        val fallbackBody = JSONObject()
            .put("appid", KugouProtocol.appId.toInt())
            .put("clientver", KugouProtocol.clientVersion.toInt())
            .put("platform", "android")
            .put("clienttime", timeMs)
            .put("userid", userId)
            .put("key", KugouProtocol.loginKey(timeMs))
            .put("area_code", 1)
            .put("mid", mid)
            .put("uuid", "-")
            .put("client_playlist", JSONArray())
            .toString()
        return post(
            "/singlecardrec.service/v1/single_card_recommend",
            null,
            cookie,
            fallbackBody,
            mapOf("card_id" to "1", "area_code" to "1", "platform" to "android"),
        ).kugouHomeRecommendations(vip)
    }

    private fun conceptSingleCardBody(): String = JSONObject()
        .put("source_mixsong", "")
        .put("tagid", "")
        .toString()

    fun playlists(cookie: String, page: Int, pageSize: Int, vip: Boolean): KugouHomePlaylistPage {
        require(page > 0 && pageSize > 0)
        val values = identity(cookie)
        val time = ((clock() + 500) / 1_000).toString()
        val body = JSONObject().put("appid", KugouProtocol.appId.toInt())
            .put("mid", values["KUGOU_API_MID"]).put("clientver", KugouProtocol.clientVersion.toInt())
            .put("platform", "android").put("clienttime", time)
            .put("userid", values["userid"]?.toLongOrNull() ?: 0L)
            .put("module_id", 1).put("page", page).put("pagesize", pageSize)
            .put("key", KugouProtocol.loginKey(time.toLong()))
            .put("special_recommend", JSONObject().put("withtag", 1).put("withsong", 1)
                .put("sort", 1).put("ugc", 1).put("is_selected", 0).put("withrecommend", 1)
                .put("area_code", 1).put("categoryid", 0))
            .put("req_multi", 1).put("retrun_min", 5).put("return_special_falg", 1).toString()
        return post("/v2/special_recommend", "specialrec.service.kugou.com", cookie, body)
            .kugouHomePlaylists(page, pageSize, vip)
    }

    internal fun identity(cookie: String): Map<String, String> = anonymousDevice + cookie.cookieValues()

    private fun signedParams(cookie: String, extra: Map<String, String> = emptyMap()): LinkedHashMap<String, String> {
        val values = identity(cookie)
        val mid = values["KUGOU_API_MID"].orEmpty()
        val dfid = values["dfid"].orEmpty().ifBlank {
            if (mid.isBlank()) "-" else KugouProtocol.fallbackDfidForMid(mid)
        }
        return linkedMapOf(
            "dfid" to dfid,
            "mid" to mid,
            "uuid" to "-",
            "appid" to KugouProtocol.appId,
            "clientver" to KugouProtocol.clientVersion,
            "clienttime" to (clock() / 1_000).toString(),
        ).apply {
            values["token"]?.takeIf(String::isNotBlank)?.let { put("token", it) }
            values["userid"]?.takeIf { it.isNotBlank() && it != "0" }?.let { put("userid", it) }
            putAll(extra)
        }
    }

    internal fun post(path: String, router: String?, cookie: String, body: String,
                     extra: Map<String, String> = emptyMap()): JSONObject {
        val params = signedParams(cookie, extra)
        val response = send(KugouProtocol.signedAndroidUrl("https://gateway.kugou.com$path", params, body),
            body, cookie, kugouAndroidHeaders(params, router))
        response.requireKugouHomeSuccess()
        return response
    }
}

/** 酷狗首页展示的官方推荐货架上限（货架 2~4，货架 1 由本机相似推荐独立维护）。 */
internal const val KUGOU_HOME_OFFICIAL_SHELF_LIMIT = 3

/** 概念版首页聚合推荐的候选歌曲卡片及对应模块名（按官方优先序排列）。 */
internal val KUGOU_HOME_YOUTH_CARD_CANDIDATES: List<Pair<Int, String>> = listOf(
    3001 to "y_song_module_1",
    3005 to "y_song_module_5",
    3101 to "y_hot",
    3006 to "y_song_module_6",
    3004 to "y_song_module_4",
)

internal fun JSONObject.requireKugouHomeSuccess() {
    val error = optInt("error_code", optInt("errcode", 0))
    if (optInt("status", 1) != 1 || error != 0) {
        throw PlatformApiException(optString("error_msg").ifBlank { optString("msg") }
            .ifBlank { "酷狗推荐请求失败，请重试" }, error)
    }
}

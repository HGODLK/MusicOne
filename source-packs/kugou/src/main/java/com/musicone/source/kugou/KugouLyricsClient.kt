package com.musicone.source.kugou

import android.util.Base64
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** 优先按概念版 /v1/search 匹配酷狗歌词，失败或无候选时回退旧版 /search，按 KRC 优先顺序尝试前若干候选。 */
internal class KugouLyricsClient(
    private val get: (String, String, Map<String, String>) -> String = { url, cookie, headers ->
        PlatformHttp.get(url, cookie, headers).text
    },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun lyrics(track: MusicTrack, cookie: String): List<TimedLyric> {
        val hash = track.kugouHashFor(AudioQuality.STANDARD)
            ?: track.qualityIds.values.firstOrNull()
            ?: track.remoteId()
        val candidates = searchConceptCandidates(track, hash, cookie)
            .ifEmpty { searchLegacyCandidates(track, hash, cookie) }
        if (candidates.isEmpty()) return emptyList()
        val downloadHeaders = kugouLyricsHeaders()
        var failure: Exception? = null
        for (candidate in candidates) {
            val id = candidate.opt("id")?.toString().orEmpty()
            val accessKey = candidate.optString("accesskey")
            if (id.isBlank() || accessKey.isBlank()) continue
            for (format in kugouLyricFormats(candidate)) {
                try {
                    val query = mapOf(
                        "ver" to "1",
                        "client" to "pc",
                        "id" to id,
                        "accesskey" to accessKey,
                        "fmt" to format,
                        "charset" to "utf8",
                    )
                    val response = JSONObject(get(
                        kugouQueryUrl("https://lyrics.kugou.com/download", query),
                        cookie,
                        downloadHeaders,
                    ))
                    val content = response.optString("content")
                    val actualFormat = response.optString("fmt").ifBlank { format }
                    val lyrics = when (actualFormat.lowercase()) {
                        "krc" -> parseKugouKrcBase64(content)
                        "lrc" -> if (content.isBlank()) emptyList() else parseLrc(
                            runCatching { String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8) }
                                .getOrDefault(content),
                        )
                        else -> emptyList()
                    }
                    if (lyrics.isNotEmpty()) {
                        return lyrics.map { it.copy(parserVersion = CURRENT_KUGOU_LYRIC_PARSER_VERSION) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = error
                }
            }
        }
        failure?.let { throw it }
        return emptyList()
    }

    private fun searchConceptCandidates(track: MusicTrack, hash: String, cookie: String): List<JSONObject> =
        runCatchingCancellable {
            val cookies = cookie.cookieValues()
            val mid = cookies["KUGOU_API_MID"].orEmpty().ifBlank { "-" }
            val dfid = cookies["dfid"].orEmpty().ifBlank {
                if (mid == "-") "-" else KugouProtocol.fallbackDfidForMid(mid)
            }
            val keyword = listOf(track.artists, track.title)
                .map(String::trim).filter(String::isNotBlank).joinToString(" - ")
                .ifBlank { track.title }
            val params = linkedMapOf(
                "appid" to KugouProtocol.appId,
                "clientver" to KUGOU_CONCEPT_LYRICS_CLIENT_VER,
                "clienttime" to (clock() / 1_000L).toString(),
                "dfid" to dfid,
                "mid" to mid,
                "uuid" to "-",
                "ver" to "1",
                "man" to "yes",
                "client" to "mobi",
                "lrctxt" to "1",
                "keyword" to keyword,
                "hash" to hash,
                "duration" to track.durationMs.coerceAtLeast(0L).toString(),
            ).apply {
                val albumAudioId = track.catalogId.trim()
                if (albumAudioId.isNotBlank() && albumAudioId != "0" && albumAudioId.all(Char::isDigit)) {
                    put("album_audio_id", albumAudioId)
                }
            }
            val url = KugouProtocol.signedAndroidUrl("https://lyrics.kugou.com/v1/search", params, "")
            val response = JSONObject(get(url, cookie, kugouAndroidHeaders(params, router = null)))
            selectKugouLyricCandidates(response)
        }.getOrDefault(emptyList())

    private fun searchLegacyCandidates(track: MusicTrack, hash: String, cookie: String): List<JSONObject> {
        val searchParams = linkedMapOf(
            "ver" to "1",
            "man" to "yes",
            "client" to "pc",
            "keyword" to track.title,
            "hash" to hash,
            "timelength" to track.durationMs.toString(),
            "lrctxt" to "1",
        )
        val search = JSONObject(get(
            kugouQueryUrl("https://lyrics.kugou.com/search", searchParams),
            cookie,
            kugouLyricsHeaders(),
        ))
        return selectKugouLyricCandidates(search)
    }
}

private const val KUGOU_CONCEPT_LYRICS_CLIENT_VER = "11440"

/** 合并 candidates 与 ugccandidates，去重后按 KRC 逐字优先、评分高优先排序并截断。 */
internal fun selectKugouLyricCandidates(search: JSONObject, limit: Int = 3): List<JSONObject> {
    val seenIds = linkedSetOf<String>()
    val merged = ArrayList<Pair<Int, JSONObject>>()
    var order = 0
    for (arrayKey in listOf("candidates", "ugccandidates")) {
        val array = search.optJSONArray(arrayKey) ?: continue
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val id = item.opt("id")?.toString().orEmpty()
            val accessKey = item.optString("accesskey")
            if (id.isBlank() || accessKey.isBlank()) continue
            if (!seenIds.add(id)) continue
            merged += order++ to item
        }
    }
    return merged.sortedWith(
        compareByDescending<Pair<Int, JSONObject>> { (_, item) ->
            item.optInt("krctype") == 1 && item.optInt("contenttype") != 1
        }.thenByDescending { (_, item) ->
            item.optInt("score", 0)
        }.thenBy { (originalIndex, _) ->
            originalIndex
        },
    ).take(limit).map { it.second }
}

internal fun kugouLyricFormats(candidate: JSONObject): List<String> {
    val preferred = if (candidate.optInt("krctype") == 1 && candidate.optInt("contenttype") != 1) "krc" else "lrc"
    return listOf(preferred, if (preferred == "krc") "lrc" else "krc")
}

private fun kugouLyricsHeaders(): Map<String, String> = mapOf(
    "KG-RC" to "1",
    "KG-THash" to "expand_search_manager.cpp:852736169:451",
    "User-Agent" to "KuGou2012-9020-ExpandSearchManager",
)


package com.musicone.source.kugou

import android.util.Log
import com.musicone.source.sdk.SourceTrackDetails
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** 向酷狗上报单曲播放记录到云端历史；概念版和普通版是两份独立的历史，两边都要提交。 */
internal class KugouRecentReporter(
    private val client: KugouContentClient = KugouContentClient(),
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val resolveMixSongId: (SourceTrackDetails, String) -> Long? = { _, _ -> null },
) {
    suspend fun report(
        track: SourceTrackDetails,
        cookie: String,
        mixSongIdResolver: (SourceTrackDetails, String) -> Long? = resolveMixSongId,
    ) {
        val session = cookie.requiredKugouSession()
        require(track.track.identity.sourceId == KUGOU_SOURCE_ID &&
            track.track.identity.accountId?.let { it != session.userId } != true) { "播放历史账号不匹配" }
        val mxid = track.track.opaqueData["catalogId"]?.toLongOrNull()?.takeIf { it > 0 }
            ?: mixSongIdResolver(track, cookie)?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("歌曲缺少MixSongID，不能提交云端播放历史")
        val timestamp = now()
        val songs = JSONArray().put(JSONObject().put("mxid", mxid).put("op", 1).put("ot", timestamp).put("pc", 1))
        val youthBody = JSONObject()
            .put("songs", songs)
            .put("userid", session.userId.toLongOrNull() ?: session.userId)
            .put("token", session.token)
            .put("type", 1)
        val standardBody = JSONObject().put("userid", session.userId).put("token", session.token)
            .put("songs", JSONArray().put(JSONObject().put("mxid", mxid).put("op", 1).put("ot", timestamp).put("pc", 1)))
        val failures = listOfNotNull(
            upload("概念版", KugouContentRequest("/playhistory/youth/v1/upload_songs", router = null, body = youthBody), cookie),
            upload("普通版", KugouContentRequest("/playhistory/v1/upload_songs", router = null,
                query = mapOf("plat" to "3"), body = standardBody), cookie),
        )
        // 只要有一边记上就算完成，整次重报会让成功的那边多记一次。
        if (failures.size == 2) throw failures.first()
    }

    private suspend fun upload(edition: String, request: KugouContentRequest, cookie: String): Exception? = try {
        requireKugouHistoryUploadSuccess(client.load(request, cookie, requireData = false))
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (error is PlatformApiException && error.apiCode in KUGOU_AUTH_EXPIRED_CODES) throw error
        runCatching {
            Log.w("KugouRecent", "${edition}播放历史上报未成功：error=${error.javaClass.simpleName} " +
                "code=${(error as? PlatformApiException)?.apiCode ?: 0}")
        }
        error
    }
}

private fun requireKugouHistoryUploadSuccess(response: JSONObject) {
    require(response.has("status") && response.optInt("status", -1) == 1 &&
        response.optInt("error_code", response.optInt("errcode", 0)) == 0) { "酷狗未确认播放历史提交成功" }
}

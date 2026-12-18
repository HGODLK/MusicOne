package com.musicone.source.netease

import android.content.Context
import com.musicone.source.sdk.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 最近播放只保存在本机实际播放过的歌曲，不再由歌曲合成专辑或歌单卡片。 */
internal class NeteaseRecentStore(context: Context) {
    private val file = File(context.filesDir, "netease-recent.json")
    private val lock = Any()
    private var cached: List<NeteaseTrack>? = null

    fun load(): List<NeteaseTrack> = synchronized(lock) { cached ?: read().also { cached = it } }

    fun record(track: NeteaseTrack) = recordAll(listOf(track))

    fun recordAll(tracks: List<NeteaseTrack>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            val current = cached ?: read().also { cached = it }
            val merged = (tracks.asReversed() + current).distinctBy(NeteaseTrack::id).take(MAX_RECENT)
            cached = merged
            runCatching { write(merged) }
        }
    }

    private fun read(): List<NeteaseTrack> = runCatching {
        if (!file.isFile) emptyList() else decodeNeteaseRecentStore(file.readText(Charsets.UTF_8))
    }.getOrDefault(emptyList())

    private fun write(tracks: List<NeteaseTrack>) {
        file.parentFile?.mkdirs()
        file.writeText(encodeNeteaseRecentStore(tracks), Charsets.UTF_8)
    }

    companion object { private const val MAX_RECENT = 200 }
}

/**
 * 读取本机最近播放文件：兼容最早的纯歌曲数组，也兼容 {tracks, albums} 结构。
 * 后者里的 albums 是以前由已播歌曲自动合成的专辑，现在忽略，只读 tracks。
 */
internal fun decodeNeteaseRecentStore(text: String): List<NeteaseTrack> = runCatching {
    val trimmed = text.trimStart()
    if (trimmed.startsWith("[")) {
        val array = JSONArray(text)
        (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.toRecentTrack() }
    } else {
        val root = JSONObject(text)
        root.optJSONArray("tracks")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.toRecentTrack() }
        }.orEmpty()
    }
}.getOrDefault(emptyList())

/** 仍写 {"tracks":[...]} 对象结构；旧版本读到没有 albums 时按空处理，下次补记会把旧 albums 字段一并去掉。 */
internal fun encodeNeteaseRecentStore(tracks: List<NeteaseTrack>): String {
    val array = JSONArray().also { values -> tracks.forEach { values.put(it.toRecentJson()) } }
    return JSONObject().put("tracks", array).toString()
}

private fun NeteaseTrack.toRecentJson(): JSONObject = JSONObject()
    .put("id", id).put("title", title).put("artists", artists).put("album", album).put("durationMs", durationMs)
    .put("artworkStart", artworkStart).put("artworkEnd", artworkEnd).put("artworkMark", artworkMark)
    .put("artworkUrl", artworkUrl).put("previewUrl", previewUrl).put("albumId", albumId).put("remoteKey", remoteKey)
    .put("sourceAccountId", sourceAccountId)
    .put("badge", accessBadge?.name).put("trial", trialAvailable).put("playable", playable)
    .put("artistRefs", JSONArray().also { array ->
        artistRefs.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name)) }
    })

private fun JSONObject.toRecentTrack(): NeteaseTrack? {
    val id = optString("id").takeIf(String::isNotBlank) ?: return null
    val badge = optString("badge").takeIf(String::isNotBlank)?.let { name ->
        runCatching { NeteaseAccessBadge.valueOf(name) }.getOrNull()
    }
    val artistArray = optJSONArray("artistRefs")
    val artistRefs = artistArray?.let { array ->
        (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { NeteaseArtist(it.optString("id"), it.optString("name")) }
        }
    }.orEmpty()
    return NeteaseTrack(
        id = id, source = NeteaseOrigin.NETEASE, title = optString("title").ifBlank { "未知歌曲" },
        artists = optString("artists"), album = optString("album"), durationMs = optLong("durationMs"),
        artworkStart = optLong("artworkStart"), artworkEnd = optLong("artworkEnd"), artworkMark = optString("artworkMark"),
        previewUrl = optString("previewUrl"), artworkUrl = optString("artworkUrl").takeIf(String::isNotBlank),
        accessBadge = badge, trialAvailable = optBoolean("trial", false), playable = optBoolean("playable", true),
        artistRefs = artistRefs, albumId = optString("albumId"), remoteKey = optString("remoteKey"),
        sourceAccountId = optString("sourceAccountId").takeIf(String::isNotBlank),
    )
}
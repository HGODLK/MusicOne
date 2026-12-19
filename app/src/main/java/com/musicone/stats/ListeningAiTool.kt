package com.musicone.stats

import android.content.Context
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 给 Mio 的只读听歌统计：只返回聚合结果，不把明细整份交给模型。
 * view：overview 总览，top 排行，track 查某首歌，pattern 时段与星期分布。
 */
internal object ListeningAiTool {
    suspend fun execute(context: Context, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val store = ListeningStore.get(context)
        val today = LocalDate.now()
        val range = ListeningRange.of(args.optString("range").ifBlank { "month" })
        val days = range.days(today)
        val limit = args.optInt("limit", 10).coerceIn(1, 50)
        val result = JSONObject().put("range", range.name.lowercase()).put("rangeLabel", range.label)
            .put("countRule", "单曲实际收听满时长65%记一次播放；拿不到时长按3分钟")
            .put("recordingSince", store.firstDay()?.let { listeningDate(it).toString() } ?: JSONObject.NULL)
            .put("recordingPaused", ListeningPreferences.paused(context))
        when (val view = args.optString("view").ifBlank { "overview" }) {
            "track" -> {
                val query = args.optString("query").trim()
                require(query.isNotEmpty()) { "查歌曲需要提供 query（歌名或歌手）" }
                val totals = store.findTracks(query, limit * 4)
                val merged = totals.groupBy { it.mergeKey }.map { (_, list) ->
                    val face = list.maxBy { it.plays }
                    JSONObject().put("title", face.title).put("artists", face.artists).put("album", face.album)
                        .put("plays", list.sumOf { it.plays }).put("playedMinutes", list.sumOf { it.playedMs } / 60_000)
                        .put("firstAt", java.time.Instant.ofEpochMilli(list.minOf { it.firstAt }).toString())
                        .put("lastAt", java.time.Instant.ofEpochMilli(list.maxOf { it.lastAt }).toString())
                        .put("bySource", JSONObject().apply { list.forEach { put(sourceLabel(it.source), it.plays) } })
                }.sortedByDescending { it.getInt("plays") }.take(limit)
                result.put("view", view).put("scope", "全部记录").put("tracks", JSONArray(merged)).put("count", merged.size)
            }
            else -> {
                val summary = ListeningStats.summarize(store.rows(days), days, limit, today)
                result.put("view", view)
                when (view) {
                    "top" -> {
                        val by = args.optString("by").ifBlank { "plays" }
                        val tracks = if (by == "time") summary.topTracksByTime else summary.topTracks
                        result.put("tracks", JSONArray(tracks.map { it.json() }))
                            .put("artists", JSONArray(summary.topArtists.map { it.json() }))
                            .put("albums", JSONArray(summary.topAlbums.map { it.json() }))
                    }
                    "pattern" -> {
                        result.put("hourMinutes", JSONArray(summary.hours.map { it / 60_000 }))
                            .put("weekdayMinutes", JSONArray(summary.heat.map { row -> row.sum() / 60_000 }))
                            .put("weekdayOrder", "周一到周日")
                            .put("peakDay", summary.peakDay?.let { listeningDate(it).toString() } ?: JSONObject.NULL)
                    }
                    "overview" -> result
                        .put("playedMinutes", summary.playedMs / 60_000).put("plays", summary.plays)
                        .put("tracks", summary.tracks).put("artists", summary.artists)
                        .put("listeningDays", summary.listeningDays).put("longestStreak", summary.longestStreak)
                        .put("sourceMinutes", JSONObject().apply { summary.sources.forEach { (id, ms) -> put(sourceLabel(id), ms / 60_000) } })
                        .put("losslessMinutes", summary.losslessMs / 60_000).put("usbMinutes", summary.usbMs / 60_000)
                        .put("topTrack", summary.topTracks.firstOrNull()?.json() ?: JSONObject.NULL)
                        .put("topArtist", summary.topArtists.firstOrNull()?.json() ?: JSONObject.NULL)
                    else -> throw IllegalArgumentException("view 只能是 overview、top、track 或 pattern")
                }
            }
        }
        result
    }

    private fun ListeningRank.json() = JSONObject().put("title", title).apply { if (subtitle.isNotBlank()) put("subtitle", subtitle) }
        .put("plays", plays).put("playedMinutes", playedMs / 60_000)
}

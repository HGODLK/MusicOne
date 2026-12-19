package com.musicone.stats

import com.musicone.source.sdk.SourceArtworkKind
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONObject

/** 一期回顾的生成结果：快照数据和它用到的全部图片。 */
internal data class ListeningRecapBuild(val data: JSONObject, val images: Collection<RecapImageRequest>)

/**
 * 生成 v2 回顾快照。字段约定：
 * - 歌曲、歌手、专辑项都带 images：按优先级排好的图片 key 列表，上层取第一张可用的；
 * - firstHeard、day 等日期都是 yyyyMMdd 整数，时间点是毫秒时间戳；
 * - 排行至少 Top 10，带次数、时长和可追溯的原始身份（音源与 id、实体引用）。
 */
internal class ListeningRecapBuilder(
    private val kind: ListeningRecapKind,
    private val period: String,
    private val days: IntRange,
    /** 从最早记录到本期结束的全部明细，用来算“第一次听到”和上期对比。 */
    private val history: List<ListeningRow>,
    private val firstRecordDay: Int?,
    private val limit: Int = 10,
) {
    private val rows = history.filter { it.day in days }
    private val counted = rows.filter { it.counted }
    private val artistIdentity = ListeningArtistIdentity(history)
    private val albumIdentity = ListeningAlbumIdentity(history)
    private val images = LinkedHashMap<String, RecapImageRequest>()

    private val wallTracks = JSONArray()

    fun build(): ListeningRecapBuild {
        val summary = ListeningStats.summarize(rows, days, limit)
        val firstTrack = firstHeard(history.filter { it.counted }) { listOf(it.mergeKey) }
        val firstArtist = firstHeard(history.filter { it.counted }) { row -> row.artistList.map { artistIdentity.key(row.source, it) } }
        val tracks = trackItems(firstTrack)
        val artists = artistItems(firstArtist)
        val data = JSONObject()
            .put("schemaVersion", 2).put("kind", kind.id).put("period", period)
            .put("from", days.first).put("to", days.last).put("generatedAt", System.currentTimeMillis())
            .put("totals", JSONObject()
                .put("playedMs", summary.playedMs).put("plays", summary.plays).put("tracks", summary.tracks)
                .put("artists", artists.count { it.getInt("plays") > 0 }).put("albums", albumGroups().count { (_, l) -> l.any { it.counted } })
                .put("listeningDays", summary.listeningDays).put("longestStreak", summary.longestStreak)
                .put("newArtists", artists.count { it.optInt("firstHeard") in days }))
            .put("topTracks", JSONArray(tracks.take(limit)))
            .put("topArtists", JSONArray(artists.take(limit)))
            .put("topAlbums", JSONArray(albumItems().take(limit)))
            .put("moments", moments())
            .put("daily", daily())
            .put("monthly", monthly())
            .put("newArtists", JSONArray(artists.filter { it.optInt("firstHeard") in days }.take(20)))
            .put("slots", slots())
            .put("sources", sources())
            .put("quality", JSONObject().put("losslessMs", summary.losslessMs).put("hiResMs", summary.hiResMs)
                .put("usbMs", summary.usbMs).put("autoMixCount", summary.autoMixCount))
            .put("hours", JSONArray(summary.hours))
            .put("comparison", comparison(summary))
            .put("wall", wall()).put("wallTracks", wallTracks)
        return ListeningRecapBuild(data, images.values)
    }

    // ---------- 图片 ----------

    private fun trackImage(row: ListeningRow): String? {
        if (row.artworkUrl.isBlank()) return null
        return image(RecapImageRequest("track:${row.source}:${row.trackId}", SourceArtworkKind.TRACK, row.source, row.artworkUrl))
    }

    private fun albumImage(row: ListeningRow): String? {
        val identity = row.albumId.ifBlank { albumIdentity.key(row) ?: return null }
        if (row.artworkUrl.isBlank() && row.albumRef == null) return null
        return image(RecapImageRequest("album:${row.source}:$identity", SourceArtworkKind.ALBUM, row.source, row.artworkUrl,
            row.albumRef?.toStoredText(), row.album))
    }

    private fun artistImage(source: String, artist: ListeningArtist): String? {
        val ref = artist.ref ?: return null
        return image(RecapImageRequest("artist:$source:${ref.id.ifBlank { listeningNormalize(artist.name) }}", SourceArtworkKind.ARTIST,
            source, ref = ref.toStoredText(), name = artist.name))
    }

    private fun image(request: RecapImageRequest): String { images.putIfAbsent(request.key, request); return request.key }

    // ---------- 歌曲 ----------

    /** 合并后的歌曲：代表身份取次数最多的音源，图片按身份次数排序，先歌曲封面再专辑封面。 */
    private fun trackItems(firstHeard: Map<String, Int>): List<JSONObject> = rows.groupBy { it.mergeKey }.map { (key, list) ->
        val identities = list.groupBy { it.source to it.trackId }.entries
            .sortedWith(compareByDescending<Map.Entry<Pair<String, String>, List<ListeningRow>>> { e -> e.value.count { it.counted } }
                .thenByDescending { e -> e.value.sumOf { it.playedMs } })
        val face = identities.first().value.last()
        val playedDays = list.filter { it.counted }.map { it.day }.distinct().sorted()
        val perDay = list.filter { it.counted }.groupingBy { it.day }.eachCount()
        val peak = perDay.maxByOrNull { it.value }
        JSONObject().put("key", key).put("title", face.title).put("artists", face.artists).put("album", face.album)
            .put("plays", list.count { it.counted }).put("playedMs", list.sumOf { it.playedMs })
            .put("days", playedDays.size).put("longestStreak", ListeningStats.longestStreak(playedDays))
            .put("maxDayPlays", peak?.value ?: 0).put("maxDay", peak?.key ?: JSONObject.NULL)
            .put("firstHeard", firstHeard[key] ?: JSONObject.NULL)
            .put("sources", JSONArray(identities.map { (id, items) ->
                JSONObject().put("source", id.first).put("label", sourceLabel(id.first)).put("trackId", id.second)
                    .put("plays", items.count { it.counted }).put("playedMs", items.sumOf { it.playedMs })
            }))
            .put("images", JSONArray(identities.flatMap { (_, items) -> listOfNotNull(trackImage(items.last()), albumImage(items.last())) }.distinct()))
    }.sortedWith(compareByDescending<JSONObject> { it.getInt("plays") }.thenByDescending { it.getLong("playedMs") })

    /** 回顾里引用单首歌时用的精简信息。 */
    private fun trackRef(row: ListeningRow): JSONObject = JSONObject().put("title", row.title).put("artists", row.artists)
        .put("album", row.album).put("source", row.source).put("trackId", row.trackId).put("at", row.startedAt)
        .put("images", JSONArray(listOfNotNull(trackImage(row), albumImage(row)).distinct()))

    /** 一组明细里最常听的那首（按计数次数，其次时长），取它最近一次的那行作代表。 */
    private fun topTrackOf(list: List<ListeningRow>): JSONObject? {
        val group = list.groupBy { it.mergeKey }.entries.maxWithOrNull(
            compareBy<Map.Entry<String, List<ListeningRow>>> { e -> e.value.count { it.counted } }.thenBy { e -> e.value.sumOf { it.playedMs } })
            ?: return null
        return trackRef(group.value.last()).put("plays", group.value.count { it.counted }).put("playedMs", group.value.sumOf { it.playedMs })
    }

    // ---------- 歌手 ----------

    private data class ArtistHit(val row: ListeningRow, val artist: ListeningArtist, val share: Long)

    private fun artistHits(list: List<ListeningRow>): Map<String, List<ArtistHit>> = list.flatMap { row ->
        val artists = row.artistList.filter { listeningNormalize(it.name).isNotEmpty() }
        // 多人合作时时长平分，次数各算一次。
        artists.map { artistIdentity.key(row.source, it) to ArtistHit(row, it, row.playedMs / artists.size.coerceAtLeast(1)) }
    }.groupBy({ it.first }, { it.second })

    private fun artistItems(firstHeard: Map<String, Int>): List<JSONObject> = artistHits(rows).map { (key, hits) ->
        val name = hits.groupingBy { it.artist.name }.eachCount().maxBy { it.value }.key
        val bySource = hits.groupBy { it.row.source to (it.artist.ref?.id ?: "") }.entries
            .sortedByDescending { e -> e.value.count { it.row.counted } }
        JSONObject().put("key", key).put("name", name)
            .put("plays", hits.count { it.row.counted }).put("playedMs", hits.sumOf { it.share })
            .put("firstHeard", firstHeard[key] ?: JSONObject.NULL)
            .put("refs", JSONArray(bySource.mapNotNull { (id, items) ->
                JSONObject().put("source", id.first).put("label", sourceLabel(id.first)).put("plays", items.count { it.row.counted })
                    .apply { items.first().artist.ref?.let { put("ref", JSONObject(it.toStoredText())) } }
            }))
            .put("images", JSONArray(bySource.mapNotNull { (_, items) -> artistImage(items.first().row.source, items.first().artist) }.distinct()))
            .put("firstTrack", hits.asSequence().map { it.row }.filter { it.counted && it.day == firstHeard[key] }
                .minByOrNull { it.startedAt }?.let(::trackRef))
            .put("topTrack", topTrackOf(hits.map { it.row }) ?: JSONObject.NULL)
    }.sortedWith(compareByDescending<JSONObject> { it.getInt("plays") }.thenByDescending { it.getLong("playedMs") })

    // ---------- 专辑 ----------

    private fun albumGroups() = rows.mapNotNull { row -> albumIdentity.key(row)?.let { it to row } }.groupBy({ it.first }, { it.second })

    private fun albumItems(): List<JSONObject> = albumGroups().map { (key, list) ->
        val identities = list.groupBy { it.source to it.albumId }.entries.sortedByDescending { e -> e.value.count { it.counted } }
        val face = identities.first().value.last()
        JSONObject().put("key", key).put("title", face.album).put("artist", face.artistList.firstOrNull()?.name.orEmpty())
            .put("plays", list.count { it.counted }).put("playedMs", list.sumOf { it.playedMs })
            .put("sources", JSONArray(identities.map { (id, items) ->
                JSONObject().put("source", id.first).put("label", sourceLabel(id.first)).put("albumId", id.second)
                    .put("plays", items.count { it.counted })
                    .apply { items.first().albumRef?.let { put("ref", JSONObject(it.toStoredText())) } }
            }))
            .put("images", JSONArray(identities.mapNotNull { (_, items) -> albumImage(items.last()) ?: trackImage(items.last()) }.distinct()))
    }.sortedWith(compareByDescending<JSONObject> { it.getInt("plays") }.thenByDescending { it.getLong("playedMs") })

    /** 封面墙：本期听过的专辑（没专辑就用歌曲封面），按次数排序去重；年度最多 120 张，月度 40 张。 */
    private fun wall(): JSONArray {
        val cap = if (kind == ListeningRecapKind.YEAR) 120 else 40
        val entries = rows.groupBy { albumIdentity.key(it) ?: "track:" + it.mergeKey }.entries
            .sortedByDescending { e -> e.value.count { it.counted } * 1_000_000_000L + e.value.sumOf { it.playedMs } / 1000 }
            .mapNotNull { (_, list) ->
                val row = list.last()
                (albumImage(row) ?: trackImage(row))?.let { it to row }
            }.distinctBy { it.first }.take(cap)
        entries.forEach { (key, row) ->
            wallTracks.put(JSONObject().put("title", row.title).put("artists", row.artists)
                .put("album", row.album).put("images", JSONArray(listOf(key))))
        }
        return JSONArray(entries.map { it.first })
    }

    // ---------- 时刻与分布 ----------

    private fun moments(): JSONObject {
        // 最晚的一次：凌晨 0~5 点算前一天的深夜，比晚上 11 点更晚。
        val late = rows.maxByOrNull { row ->
            val time = listeningLocal(row.startedAt).toLocalTime().toSecondOfDay()
            if (time < 5 * 3600) time + 86_400 else time
        }
        val byDay = rows.groupBy { it.day }
        val peak = byDay.maxByOrNull { (_, list) -> list.sumOf { it.playedMs } }
        return JSONObject()
            .put("first", counted.firstOrNull()?.let(::trackRef) ?: JSONObject.NULL)
            .put("last", counted.lastOrNull()?.let(::trackRef) ?: JSONObject.NULL)
            .put("lateNight", late?.let(::trackRef) ?: JSONObject.NULL)
            .put("peakDay", peak?.let { (day, list) ->
                JSONObject().put("day", day).put("playedMs", list.sumOf { it.playedMs }).put("plays", list.count { it.counted })
                    .put("track", topTrackOf(list) ?: JSONObject.NULL)
            } ?: JSONObject.NULL)
    }

    /** 逐日数据，年度也保留每一天（没听的天为 0）。 */
    private fun daily(): JSONArray {
        val byDay = rows.groupBy { it.day }
        val start = listeningDate(days.first); val end = listeningDate(days.last)
        return JSONArray((0..ChronoUnit.DAYS.between(start, end)).map { offset ->
            val day = listeningDay(start.plusDays(offset)); val list = byDay[day].orEmpty()
            JSONObject().put("day", day).put("playedMs", list.sumOf { it.playedMs }).put("plays", list.count { it.counted })
                .put("listened", list.any { it.counted })
                .put("topTrack", if (kind == ListeningRecapKind.MONTH) topTrackOf(list) else null)
        })
    }

    private fun monthly(): JSONArray = JSONArray(rows.groupBy { it.day / 100 }.toSortedMap().map { (month, list) ->
        val hits = artistHits(list)
        val topArtist = hits.maxByOrNull { (_, h) -> h.count { it.row.counted } * 1_000_000_000L + h.sumOf { it.share } / 1000 }
        JSONObject().put("month", "%d-%02d".format(month / 100, month % 100))
            .put("playedMs", list.sumOf { it.playedMs }).put("plays", list.count { it.counted })
            .put("listeningDays", list.filter { it.counted }.map { it.day }.distinct().size)
            .put("topTrack", topTrackOf(list) ?: JSONObject.NULL)
            .put("topArtist", topArtist?.let { (key, h) ->
                JSONObject().put("key", key).put("name", h.first().artist.name).put("plays", h.count { it.row.counted })
                    .put("images", JSONArray(listOfNotNull(artistImage(h.first().row.source, h.first().artist))))
            } ?: JSONObject.NULL)
    })

    /** 四个时段各自最常听的歌和歌手。 */
    private fun slots(): JSONArray = JSONArray(SLOTS.map { (label, hours) ->
        val list = rows.filter { it.hour in hours }
        val hits = artistHits(list)
        val topArtist = hits.maxByOrNull { (_, h) -> h.count { it.row.counted } * 1_000_000_000L + h.sumOf { it.share } / 1000 }
        JSONObject().put("slot", label).put("fromHour", hours.first).put("toHour", hours.last + 1)
            .put("playedMs", list.sumOf { it.playedMs }).put("plays", list.count { it.counted })
            .put("topTrack", topTrackOf(list) ?: JSONObject.NULL)
            .put("topArtist", topArtist?.let { (key, h) ->
                JSONObject().put("key", key).put("name", h.first().artist.name)
                    .put("images", JSONArray(listOfNotNull(artistImage(h.first().row.source, h.first().artist))))
            } ?: JSONObject.NULL)
    })

    private fun sources(): JSONArray {
        val total = rows.sumOf { it.playedMs }.coerceAtLeast(1)
        return JSONArray(rows.groupBy { it.source }.entries.sortedByDescending { e -> e.value.sumOf { it.playedMs } }.map { (id, list) ->
            JSONObject().put("source", id).put("label", sourceLabel(id)).put("playedMs", list.sumOf { it.playedMs })
                .put("plays", list.count { it.counted }).put("share", list.sumOf { it.playedMs }.toDouble() / total)
        })
    }

    /**
     * 与上一期对比。coverage：full 表示上一期全程都在记录，partial 表示记录在上一期中途才开始，none 表示上一期没有记录；
     * sufficient 为假时（上期听歌天数不到回顾门槛）上层应标明“数据不足”。
     */
    private fun comparison(summary: ListeningSummary): JSONObject {
        val previous = previousDays()
        val list = history.filter { it.day in previous }
        val previousDays = list.filter { it.counted }.map { it.day }.distinct().size
        val coverage = when {
            firstRecordDay == null || firstRecordDay > previous.last -> "none"
            firstRecordDay > previous.first -> "partial"
            else -> "full"
        }
        return JSONObject().put("previousPeriod", previousPeriod()).put("coverage", coverage)
            .put("sufficient", coverage != "none" && previousDays >= kind.minDays)
            .put("previous", JSONObject().put("playedMs", list.sumOf { it.playedMs }).put("plays", list.count { it.counted })
                .put("listeningDays", previousDays).put("tracks", list.filter { it.counted }.map { it.mergeKey }.distinct().size))
            .put("deltaPlayedMs", summary.playedMs - list.sumOf { it.playedMs })
            .put("deltaPlays", summary.plays - list.count { it.counted })
            .put("deltaListeningDays", summary.listeningDays - previousDays)
    }

    private fun previousDays(): IntRange = when (kind) {
        ListeningRecapKind.MONTH -> YearMonth.parse(period).minusMonths(1).let { listeningDay(it.atDay(1))..listeningDay(it.atEndOfMonth()) }
        ListeningRecapKind.YEAR -> (period.toInt() - 1).let { listeningDay(LocalDate.of(it, 1, 1))..listeningDay(LocalDate.of(it, 12, 31)) }
    }

    private fun previousPeriod(): String = when (kind) {
        ListeningRecapKind.MONTH -> YearMonth.parse(period).minusMonths(1).toString()
        ListeningRecapKind.YEAR -> (period.toInt() - 1).toString()
    }

    /** 每个 key 第一次计数播放的日期。 */
    private fun firstHeard(list: List<ListeningRow>, keys: (ListeningRow) -> List<String>): Map<String, Int> {
        val first = HashMap<String, Int>()
        list.forEach { row -> keys(row).forEach { key -> first.merge(key, row.day, ::minOf) } }
        return first
    }

    companion object {
        val SLOTS = listOf("凌晨" to 0..5, "上午" to 6..11, "下午" to 12..17, "晚上" to 18..23)
    }
}

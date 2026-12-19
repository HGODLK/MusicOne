package com.musicone.stats

import org.json.JSONArray
import org.json.JSONObject

/**
 * 给回顾页面用的统一数据模型。v2 快照按字段读取；v1 旧快照没有图片和扩展统计，对应字段为空或缺省，
 * 上层按 schemaVersion 或字段是否为空决定要不要展示。images 都是图片 key，交给 RecapRepository 换成图片。
 */
internal data class RecapTrack(
    val title: String, val artists: String, val album: String = "", val plays: Int = 0, val playedMs: Long = 0,
    val images: List<String> = emptyList(), val source: String = "", val trackId: String = "", val at: Long = 0,
    /** 以下只有排行项才有。 */
    val days: Int = 0, val longestStreak: Int = 0, val maxDayPlays: Int = 0, val maxDay: Int? = null, val firstHeard: Int? = null,
    val sources: List<RecapSourceCount> = emptyList(),
)

internal data class RecapArtist(
    val name: String, val plays: Int = 0, val playedMs: Long = 0, val images: List<String> = emptyList(),
    val firstHeard: Int? = null, val topTrack: RecapTrack? = null, val firstTrack: RecapTrack? = null, val sources: List<RecapSourceCount> = emptyList(),
)

internal data class RecapAlbum(
    val title: String, val artist: String, val plays: Int = 0, val playedMs: Long = 0, val images: List<String> = emptyList(),
    val sources: List<RecapSourceCount> = emptyList(),
)

/** 合并前各音源的原始身份与次数；ref 是音源实体引用的原样 JSON（歌手、专辑才有）。 */
internal data class RecapSourceCount(val source: String, val label: String, val id: String, val plays: Int, val ref: JSONObject? = null)

internal data class RecapDay(val day: Int, val playedMs: Long, val plays: Int, val listened: Boolean, val topTrack: RecapTrack? = null)
internal data class RecapMonth(val month: String, val playedMs: Long, val plays: Int, val listeningDays: Int,
    val topTrack: RecapTrack?, val topArtist: RecapArtist?)
internal data class RecapSlot(val label: String, val fromHour: Int, val toHour: Int, val playedMs: Long, val plays: Int,
    val topTrack: RecapTrack?, val topArtist: RecapArtist?)
internal data class RecapSourceShare(val source: String, val label: String, val playedMs: Long, val plays: Int, val share: Double)
internal data class RecapPeakDay(val day: Int, val playedMs: Long, val plays: Int, val track: RecapTrack?)

/** 与上一期对比；sufficient 为假时应标明“数据不足”，coverage 说明上一期是否全程在记录。 */
internal data class RecapComparison(val previousPeriod: String, val coverage: String, val sufficient: Boolean,
    val previousPlayedMs: Long, val previousPlays: Int, val previousListeningDays: Int,
    val deltaPlayedMs: Long, val deltaPlays: Int, val deltaListeningDays: Int)

internal data class ListeningRecapData(
    val id: String, val kind: ListeningRecapKind, val period: String, val title: String, val schemaVersion: Int,
    val from: Int, val to: Int,
    val playedMs: Long, val plays: Int, val tracks: Int, val artists: Int, val albums: Int,
    val listeningDays: Int, val longestStreak: Int, val newArtistCount: Int,
    val topTracks: List<RecapTrack>, val topArtists: List<RecapArtist>, val topAlbums: List<RecapAlbum>,
    val first: RecapTrack?, val last: RecapTrack?, val lateNight: RecapTrack?, val peakDay: RecapPeakDay?,
    val daily: List<RecapDay>, val monthly: List<RecapMonth>, val newArtists: List<RecapArtist>, val slots: List<RecapSlot>,
    val sources: List<RecapSourceShare>, val hours: List<Long>,
    val losslessMs: Long, val hiResMs: Long, val usbMs: Long, val autoMixCount: Int,
    val comparison: RecapComparison?,
    /** 封面墙用的图片 key，已按次数排序并去重；同一张图的不同 key 由 RecapRepository 再按文件去重。 */
    val wall: List<String>,
    val wallTracks: List<RecapTrack> = emptyList(),
) {
    /** 这一期回顾用到的全部图片 key（含封面墙），预加载用。 */
    val imageKeys: List<String> get() = (contentKeys + wall).distinct()

    /** 除封面墙以外，排行、时刻、月度、时段等内容用到的图片 key。 */
    val contentKeys: List<String> get() = buildList {
        topTracks.forEach { addAll(it.images) }; topArtists.forEach { addAll(it.images); it.topTrack?.let { t -> addAll(t.images) } }
        topAlbums.forEach { addAll(it.images) }
        listOfNotNull(first, last, lateNight, peakDay?.track).forEach { addAll(it.images) }
        monthly.forEach { m -> m.topTrack?.let { addAll(it.images) }; m.topArtist?.let { addAll(it.images) } }
        daily.forEach { day -> day.topTrack?.let { addAll(it.images) } }
        newArtists.forEach { it.firstTrack?.let { t -> addAll(t.images) }; addAll(it.images); it.topTrack?.let { t -> addAll(t.images) } }
        slots.forEach { s -> s.topTrack?.let { addAll(it.images) }; s.topArtist?.let { addAll(it.images) } }
    }.distinct()

    companion object {
        fun from(record: ListeningRecapRecord): ListeningRecapData {
            val d = record.data
            val version = d.optInt("schemaVersion", 1)
            val totals = if (version >= 2) d.optJSONObject("totals") ?: JSONObject() else d
            val moments = d.optJSONObject("moments") ?: JSONObject()
            val quality = d.optJSONObject("quality") ?: d
            return ListeningRecapData(
                id = record.id, kind = ListeningRecapKind.of(record.kind) ?: ListeningRecapKind.MONTH, period = record.period,
                title = ListeningRecaps.title(record), schemaVersion = version,
                from = d.optInt("from"), to = d.optInt("to"),
                playedMs = totals.optLong("playedMs"), plays = totals.optInt("plays"), tracks = totals.optInt("tracks"),
                artists = totals.optInt("artists"), albums = totals.optInt("albums"),
                listeningDays = totals.optInt("listeningDays"), longestStreak = totals.optInt("longestStreak"),
                newArtistCount = totals.optInt("newArtists"),
                topTracks = d.objects("topTracks").map(::track),
                topArtists = d.objects("topArtists").map(::artist),
                topAlbums = d.objects("topAlbums").map(::album),
                first = (moments.optJSONObject("first") ?: d.optJSONObject("first"))?.let(::track),
                last = (moments.optJSONObject("last") ?: d.optJSONObject("last"))?.let(::track),
                lateNight = (moments.optJSONObject("lateNight") ?: d.optJSONObject("latest"))?.let(::track),
                peakDay = moments.optJSONObject("peakDay")?.let { RecapPeakDay(it.optInt("day"), it.optLong("playedMs"), it.optInt("plays"),
                    it.optJSONObject("track")?.let(::track)) }
                    ?: d.optInt("peakDay", 0).takeIf { it > 0 }?.let { RecapPeakDay(it, d.optLong("peakDayMs"), 0, null) },
                daily = d.objects("daily").map { RecapDay(it.optInt("day"), it.optLong("playedMs"), it.optInt("plays"), it.optBoolean("listened"), it.optJSONObject("topTrack")?.let(::track)) },
                monthly = d.objects("monthly").map { RecapMonth(it.optString("month"), it.optLong("playedMs"), it.optInt("plays"),
                    it.optInt("listeningDays"), it.optJSONObject("topTrack")?.let(::track), it.optJSONObject("topArtist")?.let(::artist)) },
                newArtists = d.objects("newArtists").map(::artist),
                slots = d.objects("slots").map { RecapSlot(it.optString("slot"), it.optInt("fromHour"), it.optInt("toHour"),
                    it.optLong("playedMs"), it.optInt("plays"), it.optJSONObject("topTrack")?.let(::track), it.optJSONObject("topArtist")?.let(::artist)) },
                sources = if (version >= 2) d.objects("sources").map { RecapSourceShare(it.optString("source"), it.optString("label"),
                    it.optLong("playedMs"), it.optInt("plays"), it.optDouble("share", 0.0)) }
                    else d.optJSONObject("sources")?.let { old -> old.keys().asSequence().map { RecapSourceShare("", it, old.optLong(it), 0, 0.0) }.toList() }.orEmpty(),
                hours = d.optJSONArray("hours")?.let { a -> (0 until a.length()).map { a.optLong(it) } } ?: List(24) { 0L },
                losslessMs = quality.optLong("losslessMs"), hiResMs = quality.optLong("hiResMs"), usbMs = quality.optLong("usbMs"),
                autoMixCount = quality.optInt("autoMixCount"),
                comparison = d.optJSONObject("comparison")?.let { c ->
                    val previous = c.optJSONObject("previous") ?: JSONObject()
                    RecapComparison(c.optString("previousPeriod"), c.optString("coverage"), c.optBoolean("sufficient"),
                        previous.optLong("playedMs"), previous.optInt("plays"), previous.optInt("listeningDays"),
                        c.optLong("deltaPlayedMs"), c.optInt("deltaPlays"), c.optInt("deltaListeningDays"))
                },
                wall = d.optJSONArray("wall").strings(), wallTracks = d.objects("wallTracks").map(::track),
            )
        }

        private fun track(o: JSONObject) = RecapTrack(
            title = o.optString("title"), artists = o.optString("artists").ifBlank { o.optString("subtitle") }, album = o.optString("album"),
            plays = o.optInt("plays"), playedMs = o.optLong("playedMs"), images = o.optJSONArray("images").strings(),
            source = o.optString("source"), trackId = o.optString("trackId"), at = o.optLong("at"),
            days = o.optInt("days"), longestStreak = o.optInt("longestStreak"), maxDayPlays = o.optInt("maxDayPlays"),
            maxDay = o.optInt("maxDay", 0).takeIf { it > 0 }, firstHeard = o.optInt("firstHeard", 0).takeIf { it > 0 },
            sources = o.objects("sources").map { RecapSourceCount(it.optString("source"), it.optString("label"), it.optString("trackId"), it.optInt("plays")) },
        )

        private fun artist(o: JSONObject) = RecapArtist(
            name = o.optString("name").ifBlank { o.optString("title") }, plays = o.optInt("plays"), playedMs = o.optLong("playedMs"),
            images = o.optJSONArray("images").strings(), firstHeard = o.optInt("firstHeard", 0).takeIf { it > 0 },
            firstTrack = o.optJSONObject("firstTrack")?.let(::track),
            topTrack = o.optJSONObject("topTrack")?.let(::track),
            sources = o.objects("refs").map { RecapSourceCount(it.optString("source"), it.optString("label"),
                it.optJSONObject("ref")?.optString("id").orEmpty(), it.optInt("plays"), it.optJSONObject("ref")) },
        )

        private fun album(o: JSONObject) = RecapAlbum(
            title = o.optString("title"), artist = o.optString("artist").ifBlank { o.optString("subtitle") },
            plays = o.optInt("plays"), playedMs = o.optLong("playedMs"), images = o.optJSONArray("images").strings(),
            sources = o.objects("sources").map { RecapSourceCount(it.optString("source"), it.optString("label"), it.optString("albumId"),
                it.optInt("plays"), it.optJSONObject("ref")) },
        )

        private fun JSONObject.objects(name: String): List<JSONObject> =
            optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } }.orEmpty()
    }
}

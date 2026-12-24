package com.musicone.stats

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 排行里的一项；sources 记录合并前各音源的次数，详情里分开展示。 */
internal data class ListeningRank(
    val key: String, val title: String, val subtitle: String, val plays: Int, val playedMs: Long,
    val sources: Map<String, Int> = emptyMap(), val trackId: String = "", val source: String = "", val artworkUrl: String? = null,
)

/** 趋势里的一个点：label 是“12/19”或“2026-12”这类短标签。 */
internal data class ListeningPoint(val label: String, val start: Int, val playedMs: Long)

/** 一段时间的统计结果；全部由明细即时算出，不单独落库。 */
internal data class ListeningSummary(
    val days: IntRange,
    val playedMs: Long = 0, val plays: Int = 0, val tracks: Int = 0, val artists: Int = 0,
    val listeningDays: Int = 0, val longestStreak: Int = 0,
    val topTracks: List<ListeningRank> = emptyList(),
    val topTracksByTime: List<ListeningRank> = emptyList(),
    val topArtists: List<ListeningRank> = emptyList(),
    val topAlbums: List<ListeningRank> = emptyList(),
    /** 24 个小时各自的收听时长。 */
    val hours: List<Long> = List(24) { 0L },
    /** 星期一到星期日 × 每 3 小时一档的收听时长，7 行 8 列。 */
    val heat: List<List<Long>> = List(7) { List(8) { 0L } },
    val trend: List<ListeningPoint> = emptyList(),
    val sources: Map<String, Long> = emptyMap(),
    val losslessMs: Long = 0, val hiResMs: Long = 0, val usbMs: Long = 0, val autoMixCount: Int = 0,
    val peakDay: Int? = null, val peakDayMs: Long = 0,
    /** 统计页选中的范围；随数据一起到达，界面不会先换版式后换数据。 */
    val range: ListeningRange? = null,
) {
    val empty get() = playedMs <= 0
}

internal object ListeningStats {
    /** 汇总一段明细；limit 控制排行长度。 */
    fun summarize(rows: List<ListeningRow>, days: IntRange, limit: Int = 10, today: LocalDate = LocalDate.now()): ListeningSummary {
        if (rows.isEmpty()) return ListeningSummary(days, trend = trend(rows, days, today))
        val counted = rows.filter { it.counted }
        val dayList = counted.map { it.day }.distinct().sorted()
        val hours = LongArray(24)
        val heat = Array(7) { LongArray(8) }
        val byDay = HashMap<Int, Long>()
        rows.forEach { row ->
            hours[row.hour] += row.playedMs
            heat[(row.weekday - 1).coerceIn(0, 6)][row.hour / 3] += row.playedMs
            byDay.merge(row.day, row.playedMs, Long::plus)
        }
        val peak = byDay.maxByOrNull { it.value }
        val ranks = trackRanks(rows)
        return ListeningSummary(
            days = days,
            playedMs = rows.sumOf { it.playedMs },
            plays = counted.size,
            tracks = counted.map { it.mergeKey }.distinct().size,
            artists = counted.flatMap { listeningArtists(it.artists).map(::listeningNormalize) }.distinct().size,
            listeningDays = dayList.size,
            longestStreak = longestStreak(dayList),
            topTracks = ranks.sortedWith(compareByDescending<ListeningRank> { it.plays }.thenByDescending { it.playedMs }).take(limit),
            topTracksByTime = ranks.sortedByDescending { it.playedMs }.take(limit),
            topArtists = artistRanks(rows).take(limit),
            topAlbums = albumRanks(rows).take(limit),
            hours = hours.toList(),
            heat = heat.map { it.toList() },
            trend = trend(rows, days, today),
            sources = rows.groupBy { it.source }.mapValues { (_, list) -> list.sumOf { it.playedMs } }
                .entries.sortedByDescending { it.value }.associate { it.toPair() },
            losslessMs = rows.filter { it.lossless }.sumOf { it.playedMs },
            hiResMs = rows.filter { it.hiRes }.sumOf { it.playedMs },
            usbMs = rows.filter { it.usb }.sumOf { it.playedMs },
            autoMixCount = rows.count { it.autoMix },
            peakDay = peak?.key, peakDayMs = peak?.value ?: 0,
        )
    }

    /** 同一首歌按合并键归在一起；显示名取次数最多的那个音源的写法。 */
    fun trackRanks(rows: List<ListeningRow>): List<ListeningRank> = rows.groupBy { it.mergeKey }.map { (key, list) ->
        val bySource = list.filter { it.counted }.groupingBy { it.source }.eachCount()
        val face = list.groupBy { it.source to it.trackId }.maxBy { (_, items) -> items.count { it.counted } * 1_000_000_000L + items.sumOf { it.playedMs } }
        val sample = face.value.last()
        ListeningRank(key, sample.title, sample.artists, list.count { it.counted }, list.sumOf { it.playedMs },
            bySource, sample.trackId, sample.source, list.lastOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl)
    }

    private fun artistRanks(rows: List<ListeningRow>): List<ListeningRank> {
        val plays = HashMap<String, Int>(); val time = HashMap<String, Long>(); val names = HashMap<String, String>()
        rows.forEach { row ->
            val artists = listeningArtists(row.artists)
            artists.forEach { name ->
                val key = listeningNormalize(name).ifEmpty { return@forEach }
                names.putIfAbsent(key, name)
                if (row.counted) plays.merge(key, 1, Int::plus)
                // 多人合作时时长平分，避免合唱曲把总时长算多。
                time.merge(key, row.playedMs / artists.size, Long::plus)
            }
        }
        return names.map { (key, name) -> ListeningRank(key, name, "", plays[key] ?: 0, time[key] ?: 0) }
            .sortedWith(compareByDescending<ListeningRank> { it.plays }.thenByDescending { it.playedMs })
    }

    private fun albumRanks(rows: List<ListeningRow>): List<ListeningRank> = rows.filter { listeningNormalize(it.album).isNotEmpty() }
        .groupBy { listeningNormalize(it.album) + "\u0001" + listeningNormalize(listeningArtists(it.artists).firstOrNull().orEmpty()) }
        .map { (key, list) -> ListeningRank(key, list.last().album, listeningArtists(list.last().artists).firstOrNull().orEmpty(),
            list.count { it.counted }, list.sumOf { it.playedMs }, artworkUrl = list.lastOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl) }
        .sortedWith(compareByDescending<ListeningRank> { it.plays }.thenByDescending { it.playedMs })

    /** 连续有计数播放的最长天数。 */
    fun longestStreak(sortedDays: List<Int>): Int {
        var best = 0; var run = 0; var previous: LocalDate? = null
        sortedDays.forEach { day ->
            val date = listeningDate(day)
            run = if (previous != null && ChronoUnit.DAYS.between(previous, date) == 1L) run + 1 else 1
            best = maxOf(best, run); previous = date
        }
        return best
    }

    /** 范围不超过 62 天时按天给点，更长按月；“全部”从第一条记录算起。 */
    private fun trend(rows: List<ListeningRow>, days: IntRange, today: LocalDate): List<ListeningPoint> {
        val first = rows.minOfOrNull { it.day }?.let(::listeningDate)
        val start = if (days.first <= 0) first ?: today else listeningDate(days.first)
        val end = minOf(if (days.last >= 99991231) today else listeningDate(days.last), maxOf(today, start))
        if (end.isBefore(start)) return emptyList()
        val byDay = rows.groupBy { it.day }.mapValues { (_, list) -> list.sumOf { it.playedMs } }
        val span = ChronoUnit.DAYS.between(start, end)
        return if (span <= 62) (0..span).map { offset ->
            val date = start.plusDays(offset); val day = listeningDay(date)
            ListeningPoint("${date.monthValue}/${date.dayOfMonth}", day, byDay[day] ?: 0)
        } else generateSequence(start.withDayOfMonth(1)) { it.plusMonths(1) }.takeWhile { !it.isAfter(end) }.map { month ->
            val from = listeningDay(month); val to = listeningDay(month.plusMonths(1).minusDays(1))
            ListeningPoint("%d-%02d".format(month.year, month.monthValue), from,
                byDay.entries.filter { it.key in from..to }.sumOf { it.value })
        }.toList()
    }
}

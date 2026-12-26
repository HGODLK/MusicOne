package com.musicone.stats

import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal fun RecapTrack.tile() = Tile(title, artists, images, plays)
private fun RecapArtist.tile() = Tile(name, keys = images, count = plays, face = true)
private fun RecapAlbum.tile() = Tile(title, artist, images, plays)
private fun date(day: Int) = "${day / 100 % 100} 月 ${day % 100} 日"
internal fun formatListeningDuration(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes < 60) "$minutes 分钟" else "${minutes / 60} 小时${if (minutes % 60 > 0) " ${minutes % 60} 分" else ""}"
}

internal class RecapBook(val recap: PreparedRecap, val note: String, private val newYear: NewYearStory? = null) {
    private val data = recap.data
    val year = data.kind == ListeningRecapKind.YEAR
    private val period = data.period.replace('-', '.')
    private val charts = listOf(data.topTracks.map { it.tile() }, data.topArtists.map { it.tile() }, data.topAlbums.map { it.tile() })
    private val categories = charts.indices.filter { charts[it].isNotEmpty() }
    private val discovery = data.newArtists.take(3)
    private val times = buildList {
        for ((hour, tag) in listOf(6 to "清晨常听", 18 to "晚间常听"))
            data.slots.find { it.fromHour == hour }?.topTrack?.let { add(tag to it) }
        data.lateNight?.let { add("最晚一次" to it) }
    }
    private val pair = listOfNotNull(data.first, data.last).map { it.tile() }
    private val bars = if (year) (1..12).map { i ->
        val month = data.monthly.find { it.month.takeLast(2).toIntOrNull() == i }
        (month?.playedMs ?: 0L) to month?.topTrack
    } else data.daily.map { it.playedMs to (it.topTrack ?: data.peakDay?.takeIf { peak -> peak.day == it.day }?.track) }
    private fun identity(tile: Tile) = (recap.image(tile.keys) as? RecapImage.Available)?.file
        ?: tile.keys.firstOrNull() ?: tile.title + tile.detail
    private val covers = (charts.first() + data.wall.map { key ->
        data.wallTracks.find { key in it.images }?.tile() ?: Tile("", keys = listOf(key))
    }).distinctBy(::identity).sortedBy { recap.image(it.keys) !is RecapImage.Available }
    private val wall = if (year && pair.size == 2) {
        val ends = pair.map(::identity)
        listOf(pair.first()) + covers.filterNot { identity(it) in ends }.take(14) + pair.last()
    } else covers.take(16)
    val scenes = buildList {
        if (newYear != null) add(Scene.NEW_YEAR)
        if (data.daily.isNotEmpty()) { add(Scene.CALENDAR); add(Scene.TREND) }
        if (data.topTracks.isNotEmpty()) add(Scene.SONG)
        if (data.topArtists.isNotEmpty()) add(Scene.ARTIST)
        if (year && data.topAlbums.isNotEmpty()) add(Scene.ALBUMS)
        if (categories.isNotEmpty()) add(Scene.RANK)
        if (year && discovery.isNotEmpty()) add(Scene.DISCOVERY)
        if (year && times.isNotEmpty()) add(Scene.CLOCK)
        if (year && data.sources.any { it.playedMs > 0 }) add(Scene.SHARE)
        if (year && pair.size == 2) add(Scene.ENDS)
        if (wall.isNotEmpty()) add(Scene.WALL)
        add(Scene.SUMMARY)
        if (newYear != null) add(Scene.NEXT_YEAR)
    }

    fun initial(scene: Scene) = when (scene) {
        Scene.TREND -> bars.indices.maxByOrNull { bars[it].first } ?: 0
        Scene.WALL -> -1
        else -> 0
    }

    fun slide(scene: Scene, i: Int, category: Int): Slide = with(data) {
        if (newYear != null && (scene == Scene.NEW_YEAR || scene == Scene.NEXT_YEAR)) return newYear.slide(scene, annual = true)
        val tag = "$period　 /　"
        val kindName = if (year) "年度" else "月度"
        when (scene) {
            Scene.CALENDAR -> Slide(scene, tag + kindName + "回顾  /  听歌日历", "$listeningDays 天",
                peakDay?.track?.let { "听得最久那天，常听 ${it.title}。" }.orEmpty(),
                buildList {
                    add("连续最长" to "$longestStreak 天")
                    peakDay?.let { add("听得最久" to date(it.day)); add("当天" to formatListeningDuration(it.playedMs)) }
                }, values = daily.map { if (it.listened) 1L else 0L },
                offset = if (year) 0 else runCatching { YearMonth.parse(period.replace('.', '-')).atDay(1).dayOfWeek.value - 1 }.getOrDefault(0))
            Scene.TREND -> {
                val (ms, song) = bars[i]
                val unit = if (year) "月" else "日"
                Slide(scene, tag + "听歌趋势", "${i + 1} $unit", song?.let { "代表曲 · ${it.title}\n${it.artists}" }
                    ?: if (ms == 0L) "这${if (year) "个月" else "一天"}没有听歌记录。" else "",
                    listOf("听歌时长" to "${ms / 60000} 分钟", "区间" to "1 — ${bars.size} $unit"),
                    values = bars.map { it.first }, selected = i, tiles = listOfNotNull(song?.tile()))
            }
            Scene.SONG -> with(topTracks.first()) {
                Slide(scene, tag + "常听单曲", title, listOf(artists, album).filter { it.isNotBlank() }.joinToString(" · ") +
                    firstHeard?.let { "\n首次收听 · ${it / 10000} 年 " + date(it) }.orEmpty(),
                    buildList {
                        add("播放" to "$plays 次")
                        if (days > 0) add("听过" to "$days 天")
                        maxDay?.let { add(date(it) to "最多 $maxDayPlays 次") }
                    }, tiles = listOf(tile()))
            }
            Scene.ARTIST -> with(topArtists.first()) {
                Slide(scene, tag + "常听歌手", name, if (artists > 0) "$artists 位歌手中，听得最多。" else "",
                    listOfNotNull("播放" to "$plays 次", topTrack?.let { "最常听" to it.title }), tiles = listOf(tile()))
            }
            Scene.ALBUMS -> with(topAlbums[i]) {
                Slide(scene, tag + "常听专辑  /  0${i + 1}", title, "$artist · $plays 次", tiles = charts[2].take(9), selected = i)
            }
            Scene.RANK -> {
                val items = charts[categories[category]].take(if (year) 10 else 5)
                val start = i / 5 * 5
                Slide(scene, tag + "常听榜", "Top ${items.size}", "${items[i].title} · ${items[i].count} 次",
                    tabs = categories.map { listOf("歌曲","歌手","专辑")[it] },
                    action = if (items.size <= 5) "" else if (start > 0) "前五名 ↑" else "第 6 — ${items.size} 名 ↓",
                    tiles = items.drop(start).take(5), selected = i - start, offset = start, category = category)
            }
            Scene.DISCOVERY -> with(discovery[i]) {
                Slide(scene, tag + "新认识的歌手  /  $newArtistCount 位", name,
                    firstTrack?.let { "第一次听见，来自 ${it.title}" } ?: topTrack?.let { "最常听 · ${it.title}" }.orEmpty(),
                    tabs = discovery.map { it.firstHeard?.let(::date) ?: it.name }, tiles = listOf(tile()), selected = i)
            }
            Scene.CLOCK -> with(times[i].second) {
                Slide(scene, tag + "听歌时段", listeningLocal(at).format(DateTimeFormatter.ofPattern("HH:mm")),
                    "$title · $artists", tabs = times.map { it.first }, tiles = listOf(tile()), selected = i)
            }
            Scene.SHARE -> {
                val sum = sources.sumOf { it.playedMs }.coerceAtLeast(1)
                val start = sources.take(i).sumOf { it.playedMs }
                val source = sources[i]
                fun percent(ms: Long) = (100.0 * ms / sum).roundToInt()
                Slide(scene, tag + "音源分布", "${percent(source.playedMs)}%", "${source.label} · 收听时长占比",
                    listOf("听歌时长" to "${source.playedMs / 60000} 分钟", "播放" to "${source.plays} 次"),
                    tabs = sources.map { it.label }, selected = i,
                    values = List(100) { if (it in percent(start) until percent(start + source.playedMs)) 1L else 0L })
            }
            Scene.ENDS -> with(if (i == 0) first!! else last!!) {
                Slide(scene, tag + "首尾两首", title, "$artists · " + date(listeningDay(listeningLocal(at).toLocalDate())),
                    tabs = listOf("第一首","最后一首"), tiles = pair, selected = i)
            }
            Scene.WALL -> Slide(scene, tag + "封面墙", if (year) "这一年的封面" else "${period.takeLast(2).trimStart('0')} 月的封面",
                this@RecapBook.wall.getOrNull(i)?.takeIf { it.title.isNotBlank() }?.let { "${it.title} · ${it.detail}" }
                    ?: "${formatListeningDuration(playedMs)}，$tracks 首歌。",
                buildList {
                    add("听歌天数" to "$listeningDays 天"); add("播放次数" to "$plays 次")
                    comparison?.takeIf { it.sufficient && it.previousPlayedMs > 0 }?.let {
                        val change = (it.deltaPlayedMs * 100.0 / it.previousPlayedMs).roundToInt()
                        add((if (year) "较上年" else "较上月") to (if (change > 0) "+$change%" else "$change%"))
                    }
                }, tiles = this@RecapBook.wall, selected = i, pinEnds = year && pair.size == 2)
            else -> Slide(scene, kindName + "总结", note.substringBefore('|'), note.substringAfter('|'), next = if (newYear != null) "继续" else "完成",
                tiles = covers.take(4), stamp = this@RecapBook.period, total = formatListeningDuration(playedMs),
                caption = listOfNotNull("$listeningDays 天", "$tracks 首歌", "$artists 位歌手".takeIf { artists > 0 }).joinToString("　·　"))
        }
    }
}

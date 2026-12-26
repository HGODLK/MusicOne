package com.musicone.stats

import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 听满歌曲时长的 65% 记一次播放；拿不到时长的按 3 分钟算。 */
internal const val LISTENING_COUNT_PERCENT = 65
internal const val LISTENING_FALLBACK_MS = 180_000L

/** 月度回顾要求当月至少 7 天听过歌，年度回顾要求上年至少 90 天。 */
internal const val MONTHLY_RECAP_DAYS = 7
internal const val YEARLY_RECAP_DAYS = 90

internal fun listeningCounts(playedMs: Long, durationMs: Long): Boolean =
    if (durationMs > 0) playedMs * 100 >= durationMs * LISTENING_COUNT_PERCENT else playedMs >= LISTENING_FALLBACK_MS

/** 去掉空白和符号、统一全半角与大小写；只留文字和数字，保证“歌名＋歌手”一样就合并。 */
internal fun listeningNormalize(text: String): String {
    val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
    return buildString { folded.forEach { if (Character.isLetterOrDigit(it)) append(it) } }
}

/** 跨音源合并键：歌名和歌手都一样就是同一首；歌名归一后为空时不合并，退回音源自己的 id。 */
internal fun listeningMergeKey(title: String, artists: String, source: String, trackId: String): String {
    val name = listeningNormalize(title)
    return if (name.isEmpty()) "id:$source:$trackId" else name + "\u0001" + listeningNormalize(artists)
}

/** 歌手字段常把多人写在一起，统计歌手时拆开各算一份。 */
private val ARTIST_SEPARATORS = Regex("""\s*(?:/|、|,|，|&|＆|;|；|\s+feat\.?\s+|\s+ft\.?\s+|\s+x\s+)\s*""", RegexOption.IGNORE_CASE)

internal fun listeningArtists(artists: String): List<String> =
    artists.split(ARTIST_SEPARATORS).map(String::trim).filter(String::isNotEmpty).distinctBy(::listeningNormalize)

/** 日期按本机时区记成 yyyyMMdd 整数，方便按天、月、年比较。 */
internal fun listeningDay(date: LocalDate): Int = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
internal fun listeningDate(day: Int): LocalDate = LocalDate.of(day / 10000, day / 100 % 100, day % 100)
internal fun listeningLocal(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()) =
    Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDateTime()

/** 统计页的时间范围；本周从周一算起。 */
internal enum class ListeningRange(val label: String) {
    WEEK("本周"), MONTH("本月"), YEAR("今年"), ALL("全部");

    fun days(today: LocalDate): IntRange = when (this) {
        WEEK -> listeningDay(today.minusDays(today.dayOfWeek.value - 1L))..listeningDay(today)
        MONTH -> listeningDay(today.withDayOfMonth(1))..listeningDay(today)
        YEAR -> listeningDay(today.withDayOfYear(1))..listeningDay(today)
        ALL -> 0..99991231
    }

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name.equals(name, true) } ?: MONTH
    }
}

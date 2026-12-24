package com.musicone.playerstyle
import com.musicone.playerpage.*

import com.musicone.softMarquee
import com.musicone.mscsHandWindowClip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.musicone.MusicSource
import com.musicone.MusicTrack
import com.musicone.contentTextDirection
import com.musicone.displayCompactLabel
import com.musicone.formatDuration
import com.musicone.musicOneUiAnnotatedString
import com.musicone.playerPrimaryArtists
import com.musicone.playerPrimaryTitle
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostTextPlaybackState
import com.musicone.sourceintegration.LocalHostElementStyle
import com.musicone.sourceintegration.LocalHostElementTrack
import com.musicone.sourceintegration.collectPlaybackState
import com.musicone.sourceintegration.styled
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 自定义文字里能嵌入的内容；写法为花括号加名称。 */
internal val MSCS_TEXT_FIELDS = listOf("title", "artist", "album", "quality", "codec", "sampleRate", "bitDepth", "bitrate",
    "position", "duration", "remaining", "clock", "date", "weekday", "index", "count", "prevLyric", "lyric", "translation", "nextLyric",
    "nextTitle", "nextArtist", "previousTitle", "previousArtist", "output", "audioSummary", "sourceName", "previousAlbum", "nextAlbum")
private val MSCS_FIELD = Regex("\\{([A-Za-z]+)(?::([^{}]+))?\\}")
/** 可以另写格式的时间类内容，如 {clock:HH:mm:ss} 或内置汉字格式 {clock:zhFull} / {clock:zhHour} / {clock:zhMin}。 */
private val MSCS_TIME_FIELDS = mapOf("clock" to "HH:mm", "date" to "M月d日", "weekday" to "EEEE")
private val MSCS_ZH_BASE_FORMATS = setOf(
    "zhFull", "zhHour", "zhHour12", "zhMin", "zhH", "zhH12", "zhM", "zhHShort", "zhMShort",
    "shichen", "shichenShort", "zhDate", "zhDateShort", "zhWeekday", "zhWeekdayShort",
)
private val MSCS_ZH_TIME_FORMATS = MSCS_ZH_BASE_FORMATS + MSCS_ZH_BASE_FORMATS.map { "${it}v" }

/** 换上实际内容；不认识的名称原样保留，没有内容的留空。 */
internal fun fillMscsText(template: String, time: (String) -> String = { "" }, value: (String) -> String?): String =
    MSCS_FIELD.replace(template) {
        val (name, format) = it.destructured
        when {
            name !in MSCS_TEXT_FIELDS || format.isNotEmpty() && name !in MSCS_TIME_FIELDS -> it.value
            format.isNotEmpty() -> time(format)
            else -> value(name).orEmpty()
        }
    }

private fun mscsTimeFormats(template: String): List<String> = MSCS_FIELD.findAll(template)
    .mapNotNull { match -> MSCS_TIME_FIELDS[match.groupValues[1]]?.let { match.groupValues[2].ifEmpty { it } } }.toList()

/** 引号里是原样显示的文字，不算格式字母。 */
private fun mscsFormatLetters(format: String) = format.replace(Regex("'[^']*'"), "")

/** 有没有用到秒，决定一秒还是一分钟更新一次；内置汉字格式均按分钟更新，不触发秒级刷新。 */
internal fun mscsTicksSeconds(template: String) = mscsTimeFormats(template).any {
    it !in MSCS_ZH_TIME_FORMATS && 's' in mscsFormatLetters(it)
}

/** 写错的时间格式在导入时就报出来。 */
internal fun validateMscsTimeFormats(template: String, label: String) = mscsTimeFormats(template).forEach { format ->
    if (format in MSCS_ZH_TIME_FORMATS) return@forEach
    require(format.length <= 40 && 'S' !in mscsFormatLetters(format) && runCatching { SimpleDateFormat(format, Locale.CHINA) }.isSuccess) {
        "$label 的时间格式不支持：$format" }
}

internal fun mscsTextFields(template: String): Set<String> = MSCS_FIELD.findAll(template).map { it.groupValues[1] }.toSet()

/** 当前唱到第几句；还没开始返回 -1。 */
internal fun mscsLyricIndex(times: List<Long>, positionMs: Long): Int = times.indexOfLast { it <= positionMs }

@Composable
internal fun MscsText(extras: MscsElementExtras, env: MscsEnvironment, modifier: Modifier, id: String) {
    val style = LocalHostElementStyle.current
    val original by rememberMscsText(extras.text.orEmpty(), env)
    val singer by remember(env) { derivedStateOf { env.signals.stage?.singer().orEmpty() } }
    val rawText = env.runtime.controls.interpolate(original).let {
        if ("{@line.singer}" in extras.text.orEmpty()) it.replace("{@line.singer}", singer) else it
    }
    val text = if (style.vertical && '\n' !in rawText) mscsVerticalChars(rawText) else rawText
    val single = extras.maxLines == 1 && !style.vertical
    val handWindow = LocalMscsLineWindow.current
    val marqueeRunning = com.musicone.LocalPlayerMotion.current
        ?.let { com.musicone.playerTextMarqueeEnabled(it.phase, it.targetContentHandoff) } ?: true
    val baseStyle = TextStyle(fontSize = 14.sp, lineHeight = 19.sp).styled(style)
    val customLineHeight = (style.lineHeight ?: style.lyrics?.lineHeight)?.let { (baseStyle.fontSize.value * it).sp }
    val metrics = env.live?.metrics?.get(id)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    Text(
        onTextLayout = if (metrics == null) ({ _ -> }) else { layout: androidx.compose.ui.text.TextLayoutResult ->
            metrics.value = mapOf("textWidth" to layout.multiParagraph.maxIntrinsicWidth / density,
                "textHeight" to layout.multiParagraph.height / density, "baseline" to layout.firstBaseline / density,
                "lineCount" to layout.lineCount.toFloat(),
                "overflow" to if (layout.hasVisualOverflow || (0 until layout.lineCount).any(layout::isLineEllipsized)) 1f else 0f)
        },
        text = if (style.fontFamily == null) musicOneUiAnnotatedString(text) else AnnotatedString(text),
        modifier = when {
            single && extras.marquee -> modifier.softMarquee(running = marqueeRunning, text = text,
                turnKey = com.musicone.sourceintegration.LocalHostElementTurnKey.current, handWindow = handWindow)
            single -> modifier.mscsHandWindowClip(handWindow)
            else -> modifier
        },
        color = style.color ?: LocalContentColor.current,
        style = baseStyle.copy(
            lineHeight = customLineHeight ?: baseStyle.lineHeight,
            textAlign = when (style.align) { HostElementAlign.CENTER -> TextAlign.Center; HostElementAlign.RIGHT -> TextAlign.Right; else -> TextAlign.Left },
            textDirection = contentTextDirection(text)),
        maxLines = if (style.vertical && extras.maxLines == 1) Int.MAX_VALUE else extras.maxLines,
        softWrap = !single,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 只订阅模板里真正用到的数据；文字没变时不重组。 */
@Composable
private fun rememberMscsText(template: String, env: MscsEnvironment): State<String> {
    val fields = remember(template) { mscsTextFields(template) }
    val row by rememberUpdatedState(LocalHostElementTrack.current)
    val player = env.playback.collectPlaybackState { HostTextPlaybackState(it.currentTrack, it.queue, it.activeQuality) }
    val preview = env.playback.rapidTrackSwitch.presentation.collectAsState()
    val pageVisible by remember(env) { derivedStateOf { env.visible } }
    val clock = rememberMscsClock(fields.any { it in MSCS_TIME_FIELDS } && pageVisible, remember(template) { mscsTicksSeconds(template) })
    return remember(template, env, player, preview, clock) { derivedStateOf {
        fillMscsText(template, { mscsTime(it, clock.value) }) { field ->
            val state = player.value
            val item = row
            val track = item?.track ?: preview.value?.track ?: state.currentTrack
            fun position() = env.signals.timeline.value
            fun previous() = state.queue.getOrNull(state.queue.indexOfFirst { it.id == state.currentTrack?.id } - 1)
            fun next(): MusicTrack? = state.queue.getOrNull(state.queue.indexOfFirst { it.id == state.currentTrack?.id }.let { if (it < 0) -1 else it + 1 })
            fun audio() = env.context.audioInfoAccessOrNull()?.audioInfo
            fun lyric(offset: Int, translated: Boolean = false): String? {
                val lyrics = env.context.lyricsDataOrNull()?.takeIf { it.state == PlayerLyricsState.READY } ?: return null
                val index = mscsLyricIndex(lyrics.lines.map { it.timeMs }, position().positionMs + lyrics.lineLeadMs) + offset
                return lyrics.lines.getOrNull(index)?.let { if (translated) it.translation else it.text }
            }
            when (field) {
                "title" -> track?.let { playerPrimaryTitle(it.title) }
                "artist" -> track?.let { playerPrimaryArtists(it.artists) }
                "album" -> track?.album
                "quality" -> track?.let { if (it.source == MusicSource.LOCAL) "原始" else state.activeQuality?.displayCompactLabel(it.source) }
                "output" -> audio()?.output
                "audioSummary" -> audio()?.summary
                "sourceName" -> track?.source?.name
                "nextAlbum" -> next()?.album
                "previousAlbum" -> previous()?.album
                "codec" -> audio()?.codec
                "sampleRate" -> audio()?.sampleRate?.takeIf { it > 0 }?.let { "${trimmed(it / 1000.0)} kHz" }
                "bitDepth" -> audio()?.bitDepth?.takeIf { it > 0 }?.let { "$it bit" }
                "bitrate" -> audio()?.bitrate?.takeIf { it > 0 }?.let { "$it kbps" }
                "position" -> formatDuration(position().positionMs)
                "duration" -> formatDuration(if (item != null) item.track.durationMs else position().durationMs)
                "remaining" -> position().let { "−" + formatDuration((it.durationMs - it.positionMs).coerceAtLeast(0L)) }
                in MSCS_TIME_FIELDS -> mscsTime(MSCS_TIME_FIELDS.getValue(field), clock.value)
                "index" -> (item?.position ?: state.queue.indexOfFirst { it.id == state.currentTrack?.id }.plus(1)).takeIf { it > 0 }?.toString()
                "count" -> state.queue.size.toString()
                "prevLyric" -> lyric(-1)
                "lyric" -> lyric(0)
                "translation" -> lyric(0, translated = true)
                "nextLyric" -> lyric(1)
                "previousTitle" -> previous()?.let { playerPrimaryTitle(it.title) }
                "previousArtist" -> previous()?.let { playerPrimaryArtists(it.artists) }
                "nextTitle" -> next()?.let { playerPrimaryTitle(it.title) }
                "nextArtist" -> next()?.let { playerPrimaryArtists(it.artists) }
                else -> null
            }
        }
    } }
}

private fun trimmed(value: Double): String = String.format(Locale.US, "%.1f", value).removeSuffix(".0")

private val MSCS_ZH_DIGITS = arrayOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九")
private val MSCS_ZH_BRANCHES = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
private val MSCS_ZH_WEEKDAYS = arrayOf("日", "一", "二", "三", "四", "五", "六")

/** 标准现代中文数字（0~59）：零、一~九、十、十一~十九、二十、二十一~五十九。 */
internal fun mscsZhStandardNumber(n: Int): String {
    val v = n.coerceIn(0, 59)
    return when {
        v < 10 -> MSCS_ZH_DIGITS[v]
        v == 10 -> "十"
        v < 20 -> "十${MSCS_ZH_DIGITS[v - 10]}"
        v % 10 == 0 -> "${MSCS_ZH_DIGITS[v / 10]}十"
        else -> "${MSCS_ZH_DIGITS[v / 10]}十${MSCS_ZH_DIGITS[v % 10]}"
    }
}

/** 标准中文小时数字：零、一~二十三（或十二小时制 一~十二）。 */
internal fun mscsZhClockHour(hour24: Int, twelveHour: Boolean = false): String {
    val h = if (twelveHour) (hour24 % 12).let { if (it == 0) 12 else it } else hour24.coerceIn(0, 23)
    return mscsZhStandardNumber(h)
}

/** 标准中文分钟数字：整、零一~零九、十~五十九。 */
internal fun mscsZhClockMinute(minute: Int): String {
    val m = minute.coerceIn(0, 59)
    return when {
        m == 0 -> "整"
        m < 10 -> "零${MSCS_ZH_DIGITS[m]}"
        else -> mscsZhStandardNumber(m)
    }
}

/** 完整中文小时表述：如“十六时”“零时”“二十三时”。 */
internal fun mscsZhHourText(hour24: Int, twelveHour: Boolean = false): String = "${mscsZhClockHour(hour24, twelveHour)}时"

/** 完整中文分钟表述：如“整”“零五分”“四十分”“二十三分”。 */
internal fun mscsZhMinuteText(minute: Int): String {
    val m = minute.coerceIn(0, 59)
    return if (m == 0) "整" else "${mscsZhClockMinute(m)}分"
}

/** 完整中文时刻表述：如“十六时四十分”“十六时整”“零时零五分”。 */
internal fun mscsZhFullTime(hour24: Int, minute: Int): String = "${mscsZhHourText(hour24)}${mscsZhMinuteText(minute)}"

/** 简雅一至两字小时数字（含 廿一~廿三），适合超窄竖槽大字排版。 */
internal fun mscsZhClockHourShort(hour24: Int): String {
    val h = hour24.coerceIn(0, 23)
    return if (h > 20) "廿${MSCS_ZH_DIGITS[h - 20]}" else mscsZhStandardNumber(h)
}

/** 简雅一至两字分钟汉字：整点为“正”，二十几/三十几用“廿/卅”。 */
internal fun mscsZhClockMinuteShort(minute: Int): String {
    val m = minute.coerceIn(0, 59)
    return when {
        m == 0 -> "正"
        m < 10 -> "零${MSCS_ZH_DIGITS[m]}"
        m == 10 -> "十"
        m < 20 -> "十${MSCS_ZH_DIGITS[m - 10]}"
        m == 20 -> "廿"
        m < 30 -> "廿${MSCS_ZH_DIGITS[m - 20]}"
        m == 30 -> "三十"
        m < 40 -> "卅${MSCS_ZH_DIGITS[m - 30]}"
        m % 10 == 0 -> "${MSCS_ZH_DIGITS[m / 10]}十"
        else -> "${MSCS_ZH_DIGITS[m / 10]}${MSCS_ZH_DIGITS[m % 10]}"
    }
}

/** 十二时辰：23:00~00:59 为子时，依次每两小时一辰。 */
internal fun mscsZhShichen(hour24: Int, short: Boolean = false): String {
    val branch = MSCS_ZH_BRANCHES[((hour24 + 1) / 2) % 12]
    return if (short) branch else "${branch}时"
}

/** 中文月日：标准为“四月十七日”，简雅为“四月十七”。 */
internal fun mscsZhDate(month1To12: Int, day1To31: Int, withDaySuffix: Boolean = true): String {
    val m = mscsZhStandardNumber(month1To12.coerceIn(1, 12))
    val d = mscsZhStandardNumber(day1To31.coerceIn(1, 31))
    return if (withDaySuffix) "${m}月${d}日" else "${m}月${d}"
}

/** 中文星期：Calendar.DAY_OF_WEEK (1=日..7=六)。 */
internal fun mscsZhWeekday(dayOfWeek1To7: Int, short: Boolean = false): String {
    val day = MSCS_ZH_WEEKDAYS[(dayOfWeek1To7 - 1).coerceIn(0, 6)]
    return if (short) "周$day" else "星期$day"
}

private fun mscsVerticalChars(text: String): String = text.toCharArray().joinToString("\n")

internal fun mscsTime(pattern: String, now: Long): String {
    if (pattern in MSCS_ZH_TIME_FORMATS) {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = cal.get(java.util.Calendar.MINUTE)
        val month = cal.get(java.util.Calendar.MONTH) + 1
        val day = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val dow = cal.get(java.util.Calendar.DAY_OF_WEEK)
        val vertical = pattern.endsWith('v')
        val base = when (pattern.removeSuffix("v")) {
            "zhFull" -> mscsZhFullTime(hour, minute)
            "zhHour" -> mscsZhHourText(hour, twelveHour = false)
            "zhHour12" -> mscsZhHourText(hour, twelveHour = true)
            "zhMin" -> mscsZhMinuteText(minute)
            "zhH" -> mscsZhClockHour(hour, twelveHour = false)
            "zhH12" -> mscsZhClockHour(hour, twelveHour = true)
            "zhM" -> mscsZhClockMinute(minute)
            "zhHShort" -> mscsZhClockHourShort(hour)
            "zhMShort" -> mscsZhClockMinuteShort(minute)
            "shichen" -> mscsZhShichen(hour, short = false)
            "shichenShort" -> mscsZhShichen(hour, short = true)
            "zhDate" -> mscsZhDate(month, day, withDaySuffix = true)
            "zhDateShort" -> mscsZhDate(month, day, withDaySuffix = false)
            "zhWeekday" -> mscsZhWeekday(dow, short = false)
            "zhWeekdayShort" -> mscsZhWeekday(dow, short = true)
            else -> ""
        }
        return if (vertical) mscsVerticalChars(base) else base
    }
    return SimpleDateFormat(pattern, Locale.CHINA).format(Date(now))
}

/** 显示秒时整秒更新，否则整分钟才更新一次。 */
@Composable
private fun rememberMscsClock(active: Boolean, seconds: Boolean): State<Long> =
    produceState(System.currentTimeMillis(), active, seconds) {
        val step = if (seconds) 1_000L else 60_000L
        while (active) {
            value = System.currentTimeMillis()
            delay(step - value % step + 5L)
        }
    }

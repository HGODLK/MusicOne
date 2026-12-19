package com.musicone.source.netease

import com.musicone.source.sdk.SourceBirthday
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/**
 * 网易云音乐当前登录账号的生日读取。
 * 复用包内现有登录 Cookie 请求 /api/v1/user/detail/{userId}，读取 profile.birthday。
 * 该字段为东八区生日的毫秒时间戳；也兼容日期字符串或年月日分字段。
 * 未登录、未设置、隐私隐藏或日期非法时返回 null。
 */
internal object NeteaseAccountBirthday {
    suspend fun birthday(session: NeteaseSession): SourceBirthday? {
        if (session.expired) return null
        val account = session.account ?: return null
        return loadNeteaseAccountBirthday(
            loggedIn = true,
            accountId = account.userId,
            credential = session.credential(),
        ) { userId, cookie ->
            runInterruptible(Dispatchers.IO) { session.api.userDetail(userId, cookie) }
        }
    }

    internal suspend fun loadNeteaseAccountBirthday(
        loggedIn: Boolean,
        accountId: String?,
        credential: String?,
        fetch: suspend (String, String) -> JSONObject,
    ): SourceBirthday? {
        if (!loggedIn || accountId.isNullOrBlank()) return null
        val cookie = credential?.takeIf(String::isNotBlank) ?: return null
        return try {
            val response = fetch(accountId, cookie)
            currentCoroutineContext().ensureActive()
            parseNeteaseBirthday(response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

internal fun parseNeteaseBirthday(response: JSONObject): SourceBirthday? {
    if (response.has("code") && response.optInt("code", 0) != 200) return null
    val data = response.optJSONObject("data")
    return listOf(
        response.optJSONObject("profile"),
        data?.optJSONObject("profile"),
        data,
        response,
    ).filterNotNull().distinct().firstNotNullOfOrNull(::parseNeteaseBirthdayFields)
}

private fun parseNeteaseBirthdayFields(value: JSONObject): SourceBirthday? {
    val raw = firstNeteaseBirthdayValue(value, listOf("birthday", "birth", "birth_date", "birthDate", "birthday_time", "birthdayTime"))
    val siblingMonth = firstNeteaseInt(value, listOf("birthmonth", "birth_month", "birthMonth", "birthday_month", "birthdayMonth"))
    val siblingYear = firstNeteaseInt(value, listOf("birthyear", "birth_year", "birthYear", "birthday_year", "birthdayYear"))
    val siblingDay = firstNeteaseInt(value, listOf("birthday_day", "birth_day", "birthDay"))
    if (siblingMonth != null && siblingDay != null) return buildNeteaseBirthday(siblingYear, siblingMonth, siblingDay)
    if (raw is JSONObject) {
        parseNeteaseBirthdayFields(raw)?.let { return it }
    }
    if (raw != null) {
        val day = neteaseIntValue(raw)
        // 部分资料接口把 birthday 当日、birthmonth 当月分开返回。
        if (siblingMonth != null && day != null && day in 1..31) {
            return buildNeteaseBirthday(siblingYear, siblingMonth, day)
        }
        parseNeteaseBirthdayValue(raw)?.let { return it }
    }
    return null
}

private fun firstNeteaseBirthdayValue(value: JSONObject, keys: List<String>): Any? {
    for (key in keys) {
        if (value.has(key) && !value.isNull(key)) return value.opt(key)
    }
    return null
}

private fun firstNeteaseInt(value: JSONObject, keys: List<String>): Int? =
    neteaseIntValue(firstNeteaseBirthdayValue(value, keys))

private fun neteaseIntValue(value: Any?): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull()
    else -> null
}

private val NETEASE_FULL_DATE = Regex("""^(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:[T\s].*)?$""")
private val NETEASE_MONTH_DAY = Regex("""^(\d{1,2})[-/.月](\d{1,2})日?$""")
private val NETEASE_COMPACT_DATE = Regex("""^(\d{4})(\d{2})(\d{2})$""")

private fun parseNeteaseBirthdayValue(value: Any): SourceBirthday? = when (value) {
    is Number -> parseNeteaseBirthdayNumber(value.toLong())
    is String -> parseNeteaseBirthdayText(value)
    else -> null
}

private fun parseNeteaseBirthdayText(text: String): SourceBirthday? {
    val value = text.trim()
    if (value.isEmpty() || value.equals("null", ignoreCase = true) ||
        value.equals("none", ignoreCase = true) || value.equals("unknown", ignoreCase = true)) return null
    if (value.startsWith("--")) {
        NETEASE_MONTH_DAY.matchEntire(value.removePrefix("--"))?.let { match ->
            return buildNeteaseBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }
    }
    NETEASE_FULL_DATE.matchEntire(value)?.let { match ->
        return buildNeteaseBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    NETEASE_COMPACT_DATE.matchEntire(value)?.let { match ->
        return buildNeteaseBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    NETEASE_MONTH_DAY.matchEntire(value)?.let { match ->
        return buildNeteaseBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
    }
    if (value.length == 4 && value.all(Char::isDigit)) {
        return buildNeteaseBirthday(null, value.substring(0, 2).toInt(), value.substring(2, 4).toInt())
    }
    return parseNeteaseBirthdayNumber(value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong() ?: return null)
}

private fun parseNeteaseBirthdayNumber(number: Long): SourceBirthday? {
    if (number <= 0L) return null
    if (number in 10_000_000L..99_999_999L) {
        val year = (number / 10_000).toInt()
        val month = ((number / 100) % 100).toInt()
        val day = (number % 100).toInt()
        val parsed = buildNeteaseBirthday(year, month, day)
        if (parsed != null || isNeteaseDefaultBirthday(year, month, day)) return parsed
        if (number >= 31_536_000L) return neteaseBirthdayFromTimestamp(number * 1_000L)
        return null
    }
    val millis = when {
        number >= 100_000_000_000L -> number
        number >= 100_000_000L -> number * 1_000L
        else -> return null
    }
    return neteaseBirthdayFromTimestamp(millis)
}

private fun neteaseBirthdayFromTimestamp(millis: Long): SourceBirthday? {
    if (millis <= 0L) return null
    // 网易云生日时间戳按东八区零点保存，按 UTC 换算会偏到前一天。
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
    calendar.timeInMillis = millis
    return buildNeteaseBirthday(
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH),
    )
}

private fun buildNeteaseBirthday(year: Int?, month: Int, day: Int): SourceBirthday? {
    val normalizedYear = when {
        year == null || year == 0 -> null
        year < 0 || year > 9999 -> return null
        else -> year
    }
    if (month !in 1..12) return null
    val maxDay = when (month) {
        2 -> if (normalizedYear == null || isNeteaseLeapYear(normalizedYear)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    if (day !in 1..maxDay) return null
    if (isNeteaseDefaultBirthday(normalizedYear ?: 0, month, day)) return null
    return SourceBirthday(normalizedYear, month, day)
}

private fun isNeteaseLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

private fun isNeteaseDefaultBirthday(year: Int, month: Int, day: Int): Boolean =
    month == 1 && day == 1 && (year == 1970 || year == 1900)
package com.musicone.source.kugou

import com.musicone.source.sdk.SourceBirthday
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/**
 * 酷狗音乐当前登录账号的生日读取。
 * 复用包内已登录态的 v3/get_my_info 资料响应（与会员检测同一请求、同一会话刷新链路），
 * 读取 data 里的 birthday；平台可能返回时间戳、yyyy-MM-dd 字符串或年月日分字段。
 * 未登录、未设置、隐藏或日期非法时返回 null。
 */
internal object KugouAccountBirthday {
    suspend fun birthday(state: KugouPackageState): SourceBirthday? {
        if (state.isExpired()) return null
        val account = state.account() ?: return null
        return loadKugouAccountBirthday(
            loggedIn = true,
            accountId = account.userId,
            credential = state.cookie(),
        ) { _ ->
            state.request { captured -> loadKugouMembership(captured.cookie) }
        }
    }

    internal suspend fun loadKugouAccountBirthday(
        loggedIn: Boolean,
        accountId: String?,
        credential: String?,
        fetch: suspend (String) -> JSONObject,
    ): SourceBirthday? {
        if (!loggedIn || accountId.isNullOrBlank()) return null
        val cookie = credential?.takeIf(String::isNotBlank) ?: return null
        return try {
            val response = fetch(cookie)
            currentCoroutineContext().ensureActive()
            parseKugouBirthday(response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

internal fun parseKugouBirthday(response: JSONObject): SourceBirthday? {
    if (response.has("status") && response.optInt("status", 0) != 1) return null
    val code = response.optInt("error_code", response.optInt("errcode", 0))
    if (code != 0) return null
    val data = response.optJSONObject("data") ?: return null
    return listOf(
        data.optJSONObject("user_info"),
        data.optJSONObject("userinfo"),
        data.optJSONObject("profile"),
        data,
        response,
    ).filterNotNull().distinct().firstNotNullOfOrNull(::parseKugouBirthdayFields)
}

private fun parseKugouBirthdayFields(value: JSONObject): SourceBirthday? {
    val raw = firstKugouBirthdayValue(value, listOf("birthday", "birth", "birth_date", "birthDate", "birthday_time", "birthdayTime"))
    val siblingMonth = firstKugouInt(value, listOf("birthmonth", "birth_month", "birthMonth", "birthday_month", "birthdayMonth"))
    val siblingYear = firstKugouInt(value, listOf("birthyear", "birth_year", "birthYear", "birthday_year", "birthdayYear"))
    val siblingDay = firstKugouInt(value, listOf("birthday_day", "birth_day", "birthDay"))
    if (siblingMonth != null && siblingDay != null) return buildKugouBirthday(siblingYear, siblingMonth, siblingDay)
    if (raw is JSONObject) {
        parseKugouBirthdayFields(raw)?.let { return it }
    }
    if (raw != null) {
        val day = kugouIntValue(raw)
        // 部分资料接口把 birthday 当日、birthmonth 当月分开返回。
        if (siblingMonth != null && day != null && day in 1..31) {
            return buildKugouBirthday(siblingYear, siblingMonth, day)
        }
        parseKugouBirthdayValue(raw)?.let { return it }
    }
    return null
}

private fun firstKugouBirthdayValue(value: JSONObject, keys: List<String>): Any? {
    for (key in keys) {
        if (value.has(key) && !value.isNull(key)) return value.opt(key)
    }
    return null
}

private fun firstKugouInt(value: JSONObject, keys: List<String>): Int? =
    kugouIntValue(firstKugouBirthdayValue(value, keys))

private fun kugouIntValue(value: Any?): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull()
    else -> null
}

private val KUGOU_FULL_DATE = Regex("""^(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:[T\s].*)?$""")
private val KUGOU_MONTH_DAY = Regex("""^(\d{1,2})[-/.月](\d{1,2})日?$""")
private val KUGOU_COMPACT_DATE = Regex("""^(\d{4})(\d{2})(\d{2})$""")

private fun parseKugouBirthdayValue(value: Any): SourceBirthday? = when (value) {
    is Number -> parseKugouBirthdayNumber(value.toLong())
    is String -> parseKugouBirthdayText(value)
    else -> null
}

private fun parseKugouBirthdayText(text: String): SourceBirthday? {
    val value = text.trim()
    if (value.isEmpty() || value.equals("null", ignoreCase = true) ||
        value.equals("none", ignoreCase = true) || value.equals("unknown", ignoreCase = true)) return null
    if (value.startsWith("--")) {
        KUGOU_MONTH_DAY.matchEntire(value.removePrefix("--"))?.let { match ->
            return buildKugouBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }
    }
    KUGOU_FULL_DATE.matchEntire(value)?.let { match ->
        return buildKugouBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    KUGOU_COMPACT_DATE.matchEntire(value)?.let { match ->
        return buildKugouBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    KUGOU_MONTH_DAY.matchEntire(value)?.let { match ->
        return buildKugouBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
    }
    if (value.length == 4 && value.all(Char::isDigit)) {
        return buildKugouBirthday(null, value.substring(0, 2).toInt(), value.substring(2, 4).toInt())
    }
    return parseKugouBirthdayNumber(value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong() ?: return null)
}

private fun parseKugouBirthdayNumber(number: Long): SourceBirthday? {
    if (number <= 0L) return null
    if (number in 10_000_000L..99_999_999L) {
        val year = (number / 10_000).toInt()
        val month = ((number / 100) % 100).toInt()
        val day = (number % 100).toInt()
        val parsed = buildKugouBirthday(year, month, day)
        if (parsed != null || isKugouDefaultBirthday(year, month, day)) return parsed
        if (number >= 31_536_000L) return kugouBirthdayFromTimestamp(number * 1_000L)
        return null
    }
    val millis = when {
        number >= 100_000_000_000L -> number
        number >= 100_000_000L -> number * 1_000L
        else -> return null
    }
    return kugouBirthdayFromTimestamp(millis)
}

private fun kugouBirthdayFromTimestamp(millis: Long): SourceBirthday? {
    if (millis <= 0L) return null
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
    calendar.timeInMillis = millis
    return buildKugouBirthday(
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH),
    )
}

private fun buildKugouBirthday(year: Int?, month: Int, day: Int): SourceBirthday? {
    val normalizedYear = when {
        year == null || year == 0 -> null
        year < 0 || year > 9999 -> return null
        else -> year
    }
    if (month !in 1..12) return null
    val maxDay = when (month) {
        2 -> if (normalizedYear == null || isKugouLeapYear(normalizedYear)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    if (day !in 1..maxDay) return null
    if (isKugouDefaultBirthday(normalizedYear ?: 0, month, day)) return null
    return SourceBirthday(normalizedYear, month, day)
}

private fun isKugouLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

private fun isKugouDefaultBirthday(year: Int, month: Int, day: Int): Boolean =
    month == 1 && day == 1 && (year == 1970 || year == 1900)
package com.musicone.source.qq

import com.musicone.source.qq.internal.PlatformHttp
import com.musicone.source.qq.internal.QQ_ANDROID_USER_AGENT
import com.musicone.source.qq.internal.qqPlaybackComm
import com.musicone.source.sdk.SourceAccountState
import com.musicone.source.sdk.SourceBirthday
import com.musicone.source.sdk.SourceSessionStatus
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
 * QQ 音乐当前登录账号的生日读取。
 * 复用包内现有登录态调用 music.UserInfo.userInfoServer/GetLoginUserInfo，读取用户资料中的 birthday。
 * 平台可能返回时间戳、yyyy-MM-dd 字符串或年月日分字段；未登录、未设置、隐藏或日期非法时返回 null。
 */
internal object QqAccountBirthday {
    private const val USER_INFO_API = "https://u.y.qq.com/cgi-bin/musicu.fcg"

    suspend fun birthday(auth: QqAuthentication): SourceBirthday? {
        val state: SourceAccountState = auth.currentAccount()
        if (auth.isExpired || state.status != SourceSessionStatus.AUTHENTICATED || state.account == null) return null
        return loadQqAccountBirthday(
            loggedIn = true,
            credential = auth.session().credential,
        ) { cookie ->
            val body = JSONObject()
                .put("comm", qqPlaybackComm(cookie))
                .put("req", JSONObject()
                    .put("module", "music.UserInfo.userInfoServer")
                    .put("method", "GetLoginUserInfo")
                    .put("param", JSONObject()))
            runInterruptible(Dispatchers.IO) {
                JSONObject(PlatformHttp.postJson(
                    url = USER_INFO_API,
                    body = body.toString(),
                    cookie = cookie,
                    headers = mapOf("Referer" to "https://y.qq.com/", "User-Agent" to QQ_ANDROID_USER_AGENT),
                    connectTimeoutMs = 5_000,
                    readTimeoutMs = 8_000,
                ).text)
            }
        }
    }

    internal suspend fun loadQqAccountBirthday(
        loggedIn: Boolean,
        credential: String?,
        fetch: suspend (String) -> JSONObject,
    ): SourceBirthday? {
        if (!loggedIn) return null
        val cookie = credential?.takeIf(String::isNotBlank) ?: return null
        return try {
            val response = fetch(cookie)
            currentCoroutineContext().ensureActive()
            parseQqBirthday(response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}

internal fun parseQqBirthday(response: JSONObject): SourceBirthday? {
    val payload = response.optJSONObject("req")?.optJSONObject("data")
        ?: response.optJSONObject("data")
        ?: response
    return listOf(
        // GetLoginUserInfo 的当前登录账号资料位于 info，不能取同级的艺人资料。
        payload.optJSONObject("info"),
        payload.optJSONObject("profile"),
        payload.optJSONObject("userInfo"),
        payload.optJSONObject("user_info"),
        payload.optJSONObject("creator"),
        payload,
        response.optJSONObject("profile"),
        response,
    ).filterNotNull().distinct().firstNotNullOfOrNull(::parseQqBirthdayFields)
}

private fun parseQqBirthdayFields(value: JSONObject): SourceBirthday? {
    val raw = firstBirthdayValue(value, listOf("birthday", "birth", "birth_date", "birthDate", "birthday_time", "birthdayTime"))
    val siblingMonth = firstInt(value, listOf("birthmonth", "birth_month", "birthMonth", "birthday_month", "birthdayMonth"))
    val siblingYear = firstInt(value, listOf("birthyear", "birth_year", "birthYear", "birthday_year", "birthdayYear"))
    val siblingDay = firstInt(value, listOf("birthday_day", "birth_day", "birthDay"))
    if (siblingMonth != null && siblingDay != null) return buildQqBirthday(siblingYear, siblingMonth, siblingDay)
    if (raw is JSONObject) {
        parseQqBirthdayFields(raw)?.let { return it }
    }
    if (raw != null) {
        val day = intValue(raw)
        // 部分资料接口把 birthday 当日、birthmonth 当月分开返回。
        if (siblingMonth != null && day != null && day in 1..31) {
            return buildQqBirthday(siblingYear, siblingMonth, day)
        }
        parseQqBirthdayValue(raw)?.let { return it }
    }
    return null
}

private fun firstBirthdayValue(value: JSONObject, keys: List<String>): Any? {
    for (key in keys) {
        if (value.has(key) && !value.isNull(key)) return value.opt(key)
    }
    return null
}

private fun firstInt(value: JSONObject, keys: List<String>): Int? =
    intValue(firstBirthdayValue(value, keys))

private fun intValue(value: Any?): Int? = when (value) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull()
    else -> null
}

private val QQ_FULL_DATE = Regex("""^(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})日?(?:[T\s].*)?$""")
private val QQ_MONTH_DAY = Regex("""^(\d{1,2})[-/.月](\d{1,2})日?$""")
private val QQ_COMPACT_DATE = Regex("""^(\d{4})(\d{2})(\d{2})$""")

private fun parseQqBirthdayValue(value: Any): SourceBirthday? = when (value) {
    is Number -> parseQqBirthdayNumber(value.toLong())
    is String -> parseQqBirthdayText(value)
    else -> null
}

private fun parseQqBirthdayText(text: String): SourceBirthday? {
    val value = text.trim()
    if (value.isEmpty() || value.equals("null", ignoreCase = true) ||
        value.equals("none", ignoreCase = true) || value.equals("unknown", ignoreCase = true)) return null
    if (value.startsWith("--")) {
        QQ_MONTH_DAY.matchEntire(value.removePrefix("--"))?.let { match ->
            return buildQqBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }
    }
    QQ_FULL_DATE.matchEntire(value)?.let { match ->
        return buildQqBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    QQ_COMPACT_DATE.matchEntire(value)?.let { match ->
        return buildQqBirthday(
            match.groupValues[1].toInt(),
            match.groupValues[2].toInt(),
            match.groupValues[3].toInt(),
        )
    }
    QQ_MONTH_DAY.matchEntire(value)?.let { match ->
        return buildQqBirthday(null, match.groupValues[1].toInt(), match.groupValues[2].toInt())
    }
    if (value.length == 4 && value.all(Char::isDigit)) {
        return buildQqBirthday(null, value.substring(0, 2).toInt(), value.substring(2, 4).toInt())
    }
    return parseQqBirthdayNumber(value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong() ?: return null)
}

private fun parseQqBirthdayNumber(number: Long): SourceBirthday? {
    if (number <= 0L) return null
    if (number in 10_000_000L..99_999_999L) {
        val year = (number / 10_000).toInt()
        val month = ((number / 100) % 100).toInt()
        val day = (number % 100).toInt()
        val parsed = buildQqBirthday(year, month, day)
        if (parsed != null || isDefaultBirthday(year, month, day)) return parsed
        if (number >= 31_536_000L) return qqBirthdayFromTimestamp(number * 1_000L)
        return null
    }
    val millis = when {
        number >= 100_000_000_000L -> number
        number >= 100_000_000L -> number * 1_000L
        else -> return null
    }
    return qqBirthdayFromTimestamp(millis)
}

private fun qqBirthdayFromTimestamp(millis: Long): SourceBirthday? {
    if (millis <= 0L) return null
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"), Locale.CHINA)
    calendar.timeInMillis = millis
    return buildQqBirthday(
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH),
    )
}

private fun buildQqBirthday(year: Int?, month: Int, day: Int): SourceBirthday? {
    val normalizedYear = when {
        year == null || year == 0 -> null
        year < 0 || year > 9999 -> return null
        else -> year
    }
    if (month !in 1..12) return null
    val maxDay = when (month) {
        2 -> if (normalizedYear == null || isLeapYear(normalizedYear)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }
    if (day !in 1..maxDay) return null
    if (isDefaultBirthday(normalizedYear ?: 0, month, day)) return null
    return SourceBirthday(normalizedYear, month, day)
}

private fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

private fun isDefaultBirthday(year: Int, month: Int, day: Int): Boolean =
    month == 1 && day == 1 && (year == 1970 || year == 1900)
package com.musicone.source.netease

import com.musicone.source.sdk.SourceAccountBirthdayProvider
import com.musicone.source.sdk.SourceBirthday
import com.musicone.source.sdk.SourceEntry
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NeteaseAccountBirthdayTest {
    private val entry = NeteaseSourceEntry()

    @Test fun entryImplementsOptionalBirthdayContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceAccountBirthdayProvider)
    }

    @Test fun parsesNormalDateFromTimestampStringAndSplitFields() {
        // 网易云生日时间戳按东八区零点保存：788889600000 即 1995-01-01。
        assertEquals(
            SourceBirthday(1995, 1, 1),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":788889600000}}""")),
        )
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"1990-05-20"}}""")),
        )
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthyear":1990,"birthmonth":5,"birthday":20}}""")),
        )
        val timestamp = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            clear()
            set(1990, Calendar.MAY, 20)
        }.timeInMillis
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseNeteaseBirthday(JSONObject().put("code", 200).put("profile", JSONObject().put("birthday", timestamp))),
        )
    }

    @Test fun parsesMonthDayOnlyWithNullYear() {
        assertEquals(
            SourceBirthday(null, 5, 20),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"05-20"}}""")),
        )
        assertEquals(
            SourceBirthday(null, 5, 20),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"0000-05-20"}}""")),
        )
        assertEquals(
            SourceBirthday(null, 5, 20),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthmonth":5,"birthday":20}}""")),
        )
        assertEquals(
            SourceBirthday(null, 2, 29),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"02-29"}}""")),
        )
    }

    @Test fun unsetValuesReturnNull() {
        val responses = listOf(
            JSONObject("""{"code":200,"profile":{}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":null}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":0}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":-1}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":""}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":"0"}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":"0000-00-00"}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":"1970-01-01"}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":"1900-01-01"}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":0L}}"""),
            JSONObject("""{"code":200,"profile":{"birthday":28800000L}}"""),
            JSONObject("""{"code":301,"profile":{"birthday":788889600000}}"""),
        )
        responses.forEach { assertNull(it.toString(), parseNeteaseBirthday(it)) }
    }

    @Test fun invalidDatesReturnNull() {
        val values = listOf(
            "1990-02-30", "1990-13-01", "1990-04-31", "1991-02-29", "1900-02-29",
            "1990-00-10", "1990-05-00", "1990-05-32", "abc", "19900520x",
        )
        values.forEach { value ->
            assertNull(value, parseNeteaseBirthday(JSONObject().put("code", 200)
                .put("profile", JSONObject().put("birthday", value))))
        }
        assertNull("20200230", parseNeteaseBirthday(JSONObject().put("code", 200)
            .put("profile", JSONObject().put("birthday", 20_200_230))))
        assertNull("-5", parseNeteaseBirthday(JSONObject().put("code", 200)
            .put("profile", JSONObject().put("birthday", -5))))
        assertEquals(
            SourceBirthday(1992, 2, 29),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"1992-02-29"}}""")),
        )
        assertEquals(
            SourceBirthday(2000, 2, 29),
            parseNeteaseBirthday(JSONObject("""{"code":200,"profile":{"birthday":"20000229"}}""")),
        )
    }

    @Test fun notLoggedInReturnsNullWithoutRequest() = runBlocking {
        assertNull(entry.birthday())
        var requested = false
        assertNull(NeteaseAccountBirthday.loadNeteaseAccountBirthday(
            loggedIn = false, accountId = "42", credential = "cookie",
        ) { _, _ ->
            requested = true
            JSONObject()
        })
        assertFalse(requested)
        assertNull(NeteaseAccountBirthday.loadNeteaseAccountBirthday(
            loggedIn = true, accountId = null, credential = "cookie",
        ) { _, _ ->
            requested = true
            JSONObject()
        })
        assertFalse(requested)
        assertNull(NeteaseAccountBirthday.loadNeteaseAccountBirthday(
            loggedIn = true, accountId = "42", credential = " ",
        ) { _, _ ->
            requested = true
            JSONObject()
        })
        assertFalse(requested)
    }

    @Test fun requestFailureReturnsNullAndCancellationIsRethrown() = runBlocking {
        assertNull(NeteaseAccountBirthday.loadNeteaseAccountBirthday(
            loggedIn = true, accountId = "42", credential = "cookie",
        ) { _, _ ->
            throw IllegalStateException("网络失败")
        })
        try {
            NeteaseAccountBirthday.loadNeteaseAccountBirthday(
                loggedIn = true, accountId = "42", credential = "cookie",
            ) { _, _ ->
                throw CancellationException("已取消")
            }
            fail("取消异常不能被吞掉")
        } catch (_: CancellationException) {
        }
    }
}
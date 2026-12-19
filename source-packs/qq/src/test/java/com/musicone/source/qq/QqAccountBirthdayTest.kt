package com.musicone.source.qq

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

class QqAccountBirthdayTest {
    private val entry = QqSourceEntry()

    @Test fun entryImplementsOptionalBirthdayContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceAccountBirthdayProvider)
    }

    @Test fun readsLoginInfoBirthdayAndIgnoresCelebrityInfo() {
        val data = JSONObject()
            .put("celebrityInfo", JSONObject().put("birthday", "1988-10-01"))
            .put("info", JSONObject().put("birthday", 19900520).put("birthdayEx", JSONObject()))
        val response = JSONObject().put("req", JSONObject().put("code", 0).put("data", data))
        assertEquals(SourceBirthday(1990, 5, 20), parseQqBirthday(response))
        data.getJSONObject("info").put("birthday", 0)
        assertNull(parseQqBirthday(response))
        data.put("profile", JSONObject().put("birthday", "06-15"))
        assertEquals(SourceBirthday(null, 6, 15), parseQqBirthday(response))
    }

    @Test fun parsesNormalDateFromStringTimestampAndSplitFields() {
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseQqBirthday(JSONObject("""{"req":{"code":0,"data":{"birthday":"1990-05-20"}}}""")),
        )
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseQqBirthday(JSONObject("""{"req":{"data":{"profile":{"birthday":"1990/05/20"}}}}""")),
        )
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseQqBirthday(JSONObject("""{"req":{"data":{"birthyear":1990,"birthmonth":5,"birthday":20}}}""")),
        )
        val timestamp = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            clear()
            set(1990, Calendar.MAY, 20)
        }.timeInMillis
        assertEquals(
            SourceBirthday(1990, 5, 20),
            parseQqBirthday(JSONObject().put("req", JSONObject().put("data", JSONObject().put("birthday", timestamp)))),
        )
    }

    @Test fun parsesMonthDayOnlyWithNullYear() {
        assertEquals(SourceBirthday(null, 5, 20), parseQqBirthday(JSONObject("""{"req":{"data":{"birthday":"05-20"}}}""")))
        assertEquals(SourceBirthday(null, 5, 20), parseQqBirthday(JSONObject("""{"req":{"data":{"birthmonth":5,"birthday":20}}}""")))
        assertEquals(SourceBirthday(null, 5, 20), parseQqBirthday(JSONObject("""{"req":{"data":{"birthday":"0000-05-20"}}}""")))
        assertEquals(SourceBirthday(null, 2, 29), parseQqBirthday(JSONObject("""{"req":{"data":{"birthday":"02-29"}}}""")))
    }

    @Test fun unsetValuesReturnNull() {
        val responses = listOf(
            JSONObject("""{"req":{"data":{}}}"""),
            JSONObject("""{"req":{"data":{"birthday":null}}}"""),
            JSONObject("""{"req":{"data":{"birthday":0}}}"""),
            JSONObject("""{"req":{"data":{"birthday":-1}}}"""),
            JSONObject("""{"req":{"data":{"birthday":""}}}"""),
            JSONObject("""{"req":{"data":{"birthday":"0"}}}"""),
            JSONObject("""{"req":{"data":{"birthday":"0000-00-00"}}}"""),
            JSONObject("""{"req":{"data":{"birthday":"1970-01-01"}}}"""),
            JSONObject("""{"req":{"data":{"birthday":"1900-01-01"}}}"""),
            JSONObject("""{"req":{"data":{"birthday":"1990-05-20"}}}""").apply {
                getJSONObject("req").getJSONObject("data").put("birthday", 0L)
            },
            JSONObject("""{"req":{"data":{"birthday":"1990-05-20"}}}""").apply {
                getJSONObject("req").getJSONObject("data").put("birthday", 28_800_000L)
            },
        )
        responses.forEach { assertNull(it.toString(), parseQqBirthday(it)) }
    }

    @Test fun invalidDatesReturnNull() {
        val values = listOf(
            "1990-02-30", "1990-13-01", "1990-04-31", "1991-02-29", "1900-02-29",
            "1990-00-10", "1990-05-00", "1990-05-32", "abc", "19900520x",
        )
        values.forEach { value ->
            assertNull(value, parseQqBirthday(JSONObject().put("req", JSONObject().put("data", JSONObject().put("birthday", value)))))
        }
        assertNull("20200230", parseQqBirthday(JSONObject().put("req", JSONObject().put("data", JSONObject().put("birthday", 20_200_230)))))
        assertNull("-5", parseQqBirthday(JSONObject().put("req", JSONObject().put("data", JSONObject().put("birthday", -5)))))
        assertNull("month 13", parseQqBirthday(JSONObject("""{"req":{"data":{"birthyear":1990,"birthmonth":13,"birthday":1}}}""")))
        assertEquals(
            SourceBirthday(1992, 2, 29),
            parseQqBirthday(JSONObject("""{"req":{"data":{"birthday":"1992-02-29"}}}""")),
        )
        assertEquals(
            SourceBirthday(2000, 2, 29),
            parseQqBirthday(JSONObject("""{"req":{"data":{"birthday":"20000229"}}}""")),
        )
    }

    @Test fun notLoggedInReturnsNullWithoutRequest() = runBlocking {
        assertNull(entry.birthday())
        var requested = false
        assertNull(QqAccountBirthday.loadQqAccountBirthday(loggedIn = false, credential = "cookie") {
            requested = true
            JSONObject()
        })
        assertFalse(requested)
        assertNull(QqAccountBirthday.loadQqAccountBirthday(loggedIn = true, credential = "  ") {
            requested = true
            JSONObject()
        })
        assertFalse(requested)
    }

    @Test fun requestFailureReturnsNullAndCancellationIsRethrown() = runBlocking {
        assertNull(QqAccountBirthday.loadQqAccountBirthday(loggedIn = true, credential = "cookie") {
            throw IllegalStateException("网络失败")
        })
        try {
            QqAccountBirthday.loadQqAccountBirthday(loggedIn = true, credential = "cookie") {
                throw CancellationException("已取消")
            }
            fail("取消异常不能被吞掉")
        } catch (_: CancellationException) {
        }
    }
}
package com.musicone.source.kugou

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

class KugouAccountBirthdayTest {
    private val entry = KugouSourceEntry()

    @Test fun entryImplementsOptionalBirthdayContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceAccountBirthdayProvider)
    }

    @Test fun parsesNormalDateFromStringTimestampAndSplitFields() {
        assertEquals(
            SourceBirthday(1995, 8, 15),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"1995-08-15"}}""")),
        )
        assertEquals(
            SourceBirthday(1995, 8, 15),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthyear":1995,"birthmonth":8,"birthday":15}}""")),
        )
        val timestamp = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            clear()
            set(1995, Calendar.AUGUST, 15)
        }.timeInMillis
        assertEquals(
            SourceBirthday(1995, 8, 15),
            parseKugouBirthday(JSONObject().put("status", 1).put("error_code", 0)
                .put("data", JSONObject().put("birthday", timestamp))),
        )
    }

    @Test fun parsesMonthDayOnlyWithNullYear() {
        assertEquals(
            SourceBirthday(null, 8, 15),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"08-15"}}""")),
        )
        assertEquals(
            SourceBirthday(null, 8, 15),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthmonth":8,"birthday":15}}""")),
        )
        assertEquals(
            SourceBirthday(null, 8, 15),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"0000-08-15"}}""")),
        )
        assertEquals(
            SourceBirthday(null, 2, 29),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"02-29"}}""")),
        )
    }

    @Test fun unsetValuesReturnNull() {
        val responses = listOf(
            JSONObject("""{"status":1,"error_code":0,"data":{}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":null}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":0}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":-1}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":""}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"0"}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"0000-00-00"}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"1970-01-01"}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"1900-01-01"}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":0L}}"""),
            JSONObject("""{"status":1,"error_code":0,"data":{"birthday":28800000L}}"""),
            JSONObject("""{"status":0,"error_code":0,"data":{"birthday":"1995-08-15"}}"""),
            JSONObject("""{"status":1,"error_code":20017,"data":{"birthday":"1995-08-15"}}"""),
        )
        responses.forEach { assertNull(it.toString(), parseKugouBirthday(it)) }
    }

    @Test fun invalidDatesReturnNull() {
        val values = listOf(
            "1995-02-30", "1995-13-01", "1995-04-31", "1995-02-29", "1900-02-29",
            "1995-00-10", "1995-08-00", "1995-08-32", "abc", "19950815x",
        )
        values.forEach { value ->
            assertNull(value, parseKugouBirthday(JSONObject().put("status", 1).put("error_code", 0)
                .put("data", JSONObject().put("birthday", value))))
        }
        assertNull("20200230", parseKugouBirthday(JSONObject().put("status", 1).put("error_code", 0)
            .put("data", JSONObject().put("birthday", 20_200_230))))
        assertNull("-5", parseKugouBirthday(JSONObject().put("status", 1).put("error_code", 0)
            .put("data", JSONObject().put("birthday", -5))))
        assertEquals(
            SourceBirthday(1996, 2, 29),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"1996-02-29"}}""")),
        )
        assertEquals(
            SourceBirthday(1996, 2, 29),
            parseKugouBirthday(JSONObject("""{"status":1,"error_code":0,"data":{"birthday":"19960229"}}""")),
        )
    }

    @Test fun notLoggedInReturnsNullWithoutRequest() = runBlocking {
        assertNull(entry.birthday())
        var requested = false
        assertNull(KugouAccountBirthday.loadKugouAccountBirthday(
            loggedIn = false, accountId = "42", credential = "cookie",
        ) {
            requested = true
            JSONObject()
        })
        assertFalse(requested)
        assertNull(KugouAccountBirthday.loadKugouAccountBirthday(
            loggedIn = true, accountId = null, credential = "cookie",
        ) {
            requested = true
            JSONObject()
        })
        assertFalse(requested)
        assertNull(KugouAccountBirthday.loadKugouAccountBirthday(
            loggedIn = true, accountId = "42", credential = " ",
        ) {
            requested = true
            JSONObject()
        })
        assertFalse(requested)
    }

    @Test fun requestFailureReturnsNullAndCancellationIsRethrown() = runBlocking {
        assertNull(KugouAccountBirthday.loadKugouAccountBirthday(
            loggedIn = true, accountId = "42", credential = "cookie",
        ) {
            throw IllegalStateException("网络失败")
        })
        try {
            KugouAccountBirthday.loadKugouAccountBirthday(
                loggedIn = true, accountId = "42", credential = "cookie",
            ) {
                throw CancellationException("已取消")
            }
            fail("取消异常不能被吞掉")
        } catch (_: CancellationException) {
        }
    }
}
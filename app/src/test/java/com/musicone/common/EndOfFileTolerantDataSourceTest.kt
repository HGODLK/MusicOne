package com.musicone

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放链路里读到文件末尾的 416：不带总长按读完处理，其余情况照常报错。 */
class EndOfFileTolerantDataSourceTest {
    private val unbounded = C.LENGTH_UNSET.toLong()

    @Test fun rangeNotSatisfiableWithoutTotalLengthEndsTheRead() {
        assertTrue("从中间往后读到末尾、服务器没给总长", isEndOfFileResponse(416, 41_000_000L, unbounded, emptyMap()))
        val matches = mapOf<String?, List<String>>(null to listOf("HTTP/1.1 416"), "content-range" to listOf("bytes */1000"))
        assertTrue("总长等于请求位置", isEndOfFileResponse(416, 1_000L, unbounded, matches))
    }

    @Test fun otherCasesStillFail() {
        assertFalse("从头读就 416 是真错误", isEndOfFileResponse(416, 0L, unbounded, emptyMap()))
        assertFalse("限定长度的请求不归这里管", isEndOfFileResponse(416, 1_000L, 500L, emptyMap()))
        assertFalse("其他状态码照常报错", isEndOfFileResponse(403, 1_000L, unbounded, emptyMap()))
        val mismatch = mapOf<String?, List<String>>("Content-Range" to listOf("bytes */900"))
        assertFalse("给了总长却对不上", isEndOfFileResponse(416, 1_000L, unbounded, mismatch))
    }

    @Test fun knownTotalDecidesWhetherItIsReallyTheEnd() {
        assertFalse("之前拿到过总长，416 不在末尾就照常报错",
            isEndOfFileResponse(416, 41_000_000L, unbounded, emptyMap(), knownTotal = 52_000_000L))
        assertTrue("请求位置正好等于已知总长才算读完",
            isEndOfFileResponse(416, 52_000_000L, unbounded, emptyMap(), knownTotal = 52_000_000L))
    }

    @Test fun totalLengthIsLearnedFromResponses() {
        val range = mapOf<String?, List<String>>("content-range" to listOf("bytes 100-999/1000"))
        assertEquals("206 的 Content-Range 带总长", 1_000L, responseTotalLength(100L, unbounded, 900L, range))
        assertEquals("从头读、不限长度时返回长度就是总长", 1_000L, responseTotalLength(0L, unbounded, 1_000L, emptyMap()))
        assertNull("从中间读又没给总长", responseTotalLength(100L, unbounded, 900L, emptyMap()))
        assertNull("限定长度的请求返回的不是总长", responseTotalLength(0L, 500L, 500L, emptyMap()))
        assertNull("长度未知", responseTotalLength(0L, unbounded, unbounded, emptyMap()))
    }

    @Test fun knownLengthsEvictLeastRecentlyUsed() {
        val lengths = KnownContentLengths(capacity = 2)
        lengths["a"] = 1L
        lengths["b"] = 2L
        assertEquals("读一次 a，b 变成最久没用的", 1L, lengths["a"])
        lengths["c"] = 3L
        assertEquals(1L, lengths["a"])
        assertNull(lengths["b"])
        assertEquals(3L, lengths["c"])
    }
}

package com.musicone.source.netease

import org.junit.Assert.*
import org.junit.Test

class SearchFallbackTest {
    @Test fun onlyForbiddenUsesDirectSearch() {
        var calls = 0
        val direct = { ++calls }
        assertEquals(5, searchWithFallback({ 5 }, direct))
        assertEquals(1, searchWithFallback({ throw NeteaseApiException("拒绝", 403) }, direct))
        val failure = NeteaseApiException("失败", 500)
        assertSame(failure, runCatching { searchWithFallback({ throw failure }, direct) }.exceptionOrNull())
        assertEquals(1, calls)
    }
}

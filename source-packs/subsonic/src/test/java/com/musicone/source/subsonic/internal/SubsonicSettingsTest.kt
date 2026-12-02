package com.musicone.source.subsonic.internal

import com.musicone.source.subsonic.subsonicExtensions
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubsonicSettingsTest {
    @Test fun extensionVersionsAreRecordedNextToNames() {
        val extensions = subsonicExtensions(JSONObject("""{"openSubsonicExtensions":[
            {"name":"songLyrics","versions":[1,2]},{"name":"transcodeOffset","versions":[1]},{"name":"","versions":[1]}]}"""))
        assertEquals(setOf("songLyrics", "songLyrics@1", "songLyrics@2", "transcodeOffset", "transcodeOffset@1"), extensions)
        val server = SubsonicServer("k", "http://a", "u", "s", "t", extensions = extensions)
        assertTrue(server.supportsStructuredLyrics)
        assertTrue(server.supportsWordLyrics)
        assertFalse(server.copy(extensions = setOf("songLyrics", "songLyrics@1")).supportsWordLyrics)
    }

    @Test fun headersParseOnePerLineAndRejectUnsafeInput() {
        val headers = parseSubsonicHeaders("CF-Access-Client-Id: abc\n\n  Cookie: a=1; b=2  \n")
        assertEquals(mapOf("CF-Access-Client-Id" to "abc", "Cookie" to "a=1; b=2"), headers)
        assertEquals(headers, parseSubsonicHeaders(formatSubsonicHeaders(headers)))
        assertTrue(parseSubsonicHeaders("  ").isEmpty())
        listOf("no colon", ": value", "Bad Name: x", "Host: evil").forEach { input ->
            assertThrows(IllegalArgumentException::class.java) { parseSubsonicHeaders(input) }
        }
    }
}

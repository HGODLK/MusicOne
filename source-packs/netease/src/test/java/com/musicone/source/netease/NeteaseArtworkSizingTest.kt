package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NeteaseArtworkSizingTest {
    private val entry = NeteaseSourceEntry()

    private fun request(url: String?, minSide: Int, reference: SourceEntityRef? = null) =
        runBlocking {
            entry.artwork(SourceArtworkRequest(SourceArtworkKind.ALBUM, url, reference, minSide))
        }

    @Test fun entryImplementsOptionalArtworkSizingContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceArtworkSizing)
    }

    @Test fun appendsParamWhenMissingAndReplacesExistingParam() {
        val base = "https://p2.music.126.net/fRplesEuiaRKFFcwU7q45w==/109951171358444757.jpg"
        assertEquals("$base?param=300y300", request(base, 250)?.url)
        assertEquals("$base?param=400y400", request("$base?param=100y100", 400)?.url)
        assertEquals("$base?foo=bar&param=300y300&x=1",
            request("$base?foo=bar&param=100y100&x=1", 300)?.url)
        assertEquals("$base?foo=bar&param=200y200", request("$base?foo=bar", 180)?.url)
        assertEquals("$base?param=300y300#cover", request("$base?param=100y100#cover", 300)?.url)
    }

    @Test fun acceptsAllFourImageHostsAndNormalizesHttp() {
        assertEquals("https://p1.music.126.net/a.jpg?param=150y150",
            request("http://p1.music.126.net/a.jpg", 120)?.url)
        assertEquals("https://p3.music.126.net/b.jpg?param=500y500",
            request("//p3.music.126.net/b.jpg", 450)?.url)
        assertEquals("https://p4.music.126.net/c.jpg?param=800y800",
            request("https://p4.music.126.net/c.jpg", 700)?.url)
    }

    @Test fun belowSmallestUsesSmallestAndAboveLimitUses2048() {
        val base = "https://p2.music.126.net/a.jpg"
        assertEquals("$base?param=100y100", request(base, 10)?.url)
        assertEquals("$base?param=150y150", request(base, 120)?.url)
        assertEquals("$base?param=1000y1000", request(base, 1000)?.url)
        assertEquals("$base?param=1080y1080", request(base, 1001)?.url)
        assertEquals("$base?param=1500y1500", request(base, 1300)?.url)
        assertEquals("$base?param=2048y2048", request(base, 99_999)?.url)
    }

    @Test fun unrecognizedHostOrMissingPathReturnsNull() {
        assertNull(request("https://m7.music.126.net/a.jpg", 300))
        assertNull(request("https://p5.music.126.net/a.jpg", 300))
        assertNull(request("https://example.com/a.jpg", 300))
        assertNull(request("https://p1.music.126.net/", 300))
        assertNull(request(" ", 300, SourceEntityRef("6452", "周杰伦", SourceArtworkKind.ARTIST)))
        assertNull(request(null, 300))
    }
}
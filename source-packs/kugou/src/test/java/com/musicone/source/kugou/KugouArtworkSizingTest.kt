package com.musicone.source.kugou

import com.musicone.source.sdk.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class KugouArtworkSizingTest {
    private val entry = KugouSourceEntry()

    private fun request(url: String?, minSide: Int, reference: SourceEntityRef? = null) =
        runBlocking {
            entry.artwork(SourceArtworkRequest(SourceArtworkKind.TRACK, url, reference, minSide))
        }

    @Test fun entryImplementsOptionalArtworkSizingContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceArtworkSizing)
    }

    @Test fun replacesStdmusicBareImageAndSingerHeadSizeSegments() {
        assertEquals("https://imge.kugou.com/stdmusic/150/20250125/20250125121901851911.jpg",
            request("https://imge.kugou.com/stdmusic/480/20250125/20250125121901851911.jpg", 100)?.url)
        assertEquals("https://imge.kugou.com/stdmusic/480/20250125/20250125121901851911.jpg",
            request("https://imge.kugou.com/stdmusic/500/20250125/20250125121901851911.jpg", 400)?.url)
        assertEquals("https://imge.kugou.com/240/cover.jpg",
            request("https://imge.kugou.com/480/cover.jpg", 200)?.url)
        assertEquals("https://singerimg.kugou.com/uploadpic/softhead/1080/20260324/20260324203006202058.jpg",
            request("https://singerimg.kugou.com/uploadpic/softhead/480/20260324/20260324203006202058.jpg", 900)?.url)
        assertEquals("https://singerimg.kugou.com/800/radwimps.jpg",
            request("https://singerimg.kugou.com/480/radwimps.jpg", 700)?.url)
    }

    @Test fun acceptsPlaceholderSizeSegmentAndPreservesQueryAndFragment() {
        assertEquals("https://imge.kugou.com/stdmusic/480/album.jpg?v=2#frag",
            request("http://imge.kugou.com/stdmusic/{size}/album.jpg?v=2#frag", 450)?.url)
        assertEquals("https://imge.kugou.com/stdmusic/300/album.jpg",
            request("//imge.kugou.com/stdmusic/240/album.jpg", 260)?.url)
    }

    @Test fun belowSmallestUsesSmallestAndAboveServerCapUses4096() {
        assertEquals("https://imge.kugou.com/stdmusic/150/cover.jpg",
            request("https://imge.kugou.com/stdmusic/480/cover.jpg", 32)?.url)
        assertEquals("https://singerimg.kugou.com/uploadpic/softhead/4096/a.jpg",
            request("https://singerimg.kugou.com/uploadpic/softhead/1080/a.jpg", 99_999)?.url)
    }

    @Test fun unrecognizedOrBlankUrlReturnsNull() {
        assertNull(request("https://example.com/stdmusic/480/cover.jpg", 300))
        assertNull(request("https://imge.kugou.com/cover.jpg", 300))
        assertNull(request("https://imge.kugou.com/stdmusic/480", 300))
        assertNull(request("https://singerimg.kugou.com/uploadpic/other/480/a.jpg", 300))
        assertNull(request("  ", 300, SourceEntityRef("3520", "周杰伦", SourceArtworkKind.ARTIST)))
        assertNull(request(null, 300))
    }
}
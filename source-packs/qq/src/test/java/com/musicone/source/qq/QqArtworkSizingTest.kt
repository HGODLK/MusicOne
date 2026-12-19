package com.musicone.source.qq

import com.musicone.source.sdk.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QqArtworkSizingTest {
    private val entry = QqSourceEntry()

    private fun request(url: String?, minSide: Int, kind: String = SourceArtworkKind.TRACK,
        reference: SourceEntityRef? = null) =
        runBlocking { entry.artwork(SourceArtworkRequest(kind, url, reference, minSide)) }

    @Test fun entryImplementsOptionalArtworkSizingContract() {
        val source: SourceEntry = entry
        assertTrue(source is SourceArtworkSizing)
    }

    @Test fun artistAndAlbumUrlsPickSmallestMeasuredTierAboveTarget() {
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R120x120M0000025NhlN2yWrP4.jpg",
            request("https://y.gtimg.cn/music/photo_new/T001R300x300M0000025NhlN2yWrP4.jpg", 100)?.url)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R300x300M0000025NhlN2yWrP4.jpg",
            request("https://y.gtimg.cn/music/photo_new/T001R150x150M0000025NhlN2yWrP4.jpg", 200)?.url)
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R500x500M0000024bjiL2aocxT.jpg",
            request("https://y.gtimg.cn/music/photo_new/T002R800x800M0000024bjiL2aocxT.jpg", 400)?.url)
    }

    @Test fun belowSmallestUsesSmallestAndAboveLimitUsesLargestAvailable() {
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R90x90M0000025NhlN2yWrP4.jpg",
            request("https://y.gtimg.cn/music/photo_new/T001R150x150M0000025NhlN2yWrP4.jpg", 1)?.url)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R1200x1200M0000025NhlN2yWrP4.jpg",
            request("https://y.gtimg.cn/music/photo_new/T001R150x150M0000025NhlN2yWrP4.jpg", 900)?.url)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R1500x1500M0000025NhlN2yWrP4.jpg",
            request("https://y.gtimg.cn/music/photo_new/T001R150x150M0000025NhlN2yWrP4.jpg", 99_999)?.url)
    }

    @Test fun httpAndProtocolRelativeUrlsNormalizeToHttpsAndKeepQueryAndFragment() {
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R500x500M0000024bjiL2aocxT.jpg?x=1#cover",
            request("http://y.gtimg.cn/music/photo_new/T002R150x150M0000024bjiL2aocxT.jpg?x=1#cover", 500)?.url)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R180x180M0000025NhlN2yWrP4.jpg",
            request("//y.gtimg.cn/music/photo_new/T001R300x300M0000025NhlN2yWrP4.jpg", 180)?.url)
    }

    @Test fun blankUrlBuildsOfficialPhotoUrlFromArtistOrAlbumReference() {
        val artist = SourceEntityRef("0025NhlN2yWrP4", "周杰伦", SourceArtworkKind.ARTIST)
        assertEquals("https://y.gtimg.cn/music/photo_new/T001R300x300M0000025NhlN2yWrP4.jpg",
            request(" ", 250, SourceArtworkKind.ARTIST, artist)?.url)
        val album = SourceEntityRef("qq-album-0024bjiL2aocxT", "十一月的萧邦", SourceArtworkKind.ALBUM)
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R800x800M0000024bjiL2aocxT.jpg",
            request(null, 700, SourceArtworkKind.ALBUM, album)?.url)
    }

    @Test fun unrecognizedHostPathOrReferenceReturnsNull() {
        assertNull(request("https://example.com/music/photo_new/T001R300x300M0000025NhlN2yWrP4.jpg", 300))
        assertNull(request("https://y.gtimg.cn/music/photo_new/T065R1080x1920M0000025NhlN2yWrP4.jpg", 300))
        assertNull(request("https://y.gtimg.cn/cover.jpg", 300))
        assertNull(request(null, 300, SourceArtworkKind.ARTIST, SourceEntityRef("0025NhlN2yWrP4", "周杰伦", SourceArtworkKind.TRACK)))
        assertNull(request(null, 300, SourceArtworkKind.ALBUM, SourceEntityRef("bad/mid", "专辑", SourceArtworkKind.ALBUM)))
        assertNull(request(null, 300))
    }
}
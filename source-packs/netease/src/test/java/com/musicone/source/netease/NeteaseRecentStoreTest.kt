package com.musicone.source.netease

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NeteaseRecentStoreTest {
    @Test fun legacySongArrayFileStillReadsTracks() {
        val tracks = decodeNeteaseRecentStore("""[{"id":"netease-1","title":"晴天","artists":"周杰伦","album":"叶惠美","durationMs":269000}]""")
        assertEquals(1, tracks.size)
        assertEquals("netease-1", tracks[0].id)
        assertEquals("1", tracks[0].remoteId())
        assertEquals("晴天", tracks[0].title)
        assertEquals("周杰伦", tracks[0].artists)
    }

    @Test fun objectFileIgnoresAutoSynthesizedAlbums() {
        val text = """{"tracks":[{"id":"netease-1","title":"成全","album":"成全","albumId":"410612618"}],
            "albums":[{"id":"410612618","title":"成全","artistName":"江辰","artworkUrl":"https://p1.music.126.net/n.jpg"}]}"""
        val tracks = decodeNeteaseRecentStore(text)
        assertEquals("只读已播歌曲，不再把旧文件里的已播专辑带进最近播放", listOf("netease-1"), tracks.map { it.id })
        assertEquals("成全", tracks[0].album)
    }

    @Test fun encodedStoreRoundTripsTracksWithoutAlbums() {
        val track = NeteaseTrack(
            id = "netease-210049", source = NeteaseOrigin.NETEASE, title = "千里之外", artists = "周杰伦、费玉清",
            album = "依然范特西", durationMs = 250_000, artworkStart = 1, artworkEnd = 2, artworkMark = "千",
            previewUrl = "", artworkUrl = "https://p1.music.126.net/a.jpg", accessBadge = NeteaseAccessBadge.VIP,
            trialAvailable = true, playable = false, artistRefs = listOf(NeteaseArtist("6452", "周杰伦")),
            albumId = "29597", sourceAccountId = "42", remoteKey = "210049",
        )
        val encoded = encodeNeteaseRecentStore(listOf(track))
        assertFalse("新文件不再写入专辑集合卡数据", encoded.contains("albums"))
        assertEquals(listOf(track), decodeNeteaseRecentStore(encoded))
        assertEquals(emptyList<NeteaseTrack>(), decodeNeteaseRecentStore("{坏数据"))
    }
}

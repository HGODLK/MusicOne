package com.musicone.source.netease

import com.musicone.source.sdk.SourceCollection
import com.musicone.source.sdk.SourcePayload
import com.musicone.source.sdk.TrackIdentity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseDiscoveryMappersTest {
    @Test fun cloudSearchArtistsAndAlbumsMapToEntitiesAndCollections() {
        val artists = JSONObject("""{"result":{"artists":[{"id":6452,"name":"周杰伦","picUrl":"http://p1.music.126.net/a.jpg","alias":["Jay Chou"]}]}}""")
            .parseSearchArtists()
        assertEquals(1, artists.size)
        assertEquals("6452", artists[0].id)
        assertEquals("https://p1.music.126.net/a.jpg", artists[0].picUrl)
        val entity = artists[0].toEntity()
        assertEquals("artist", entity.reference.kind)
        assertEquals("6452", entity.reference.id)
        assertEquals("周杰伦", entity.reference.name)
        assertEquals("netease.artist", entity.reference.payload.format)

        val albums = JSONObject("""{"result":{"albums":[{"id":32311,"name":"神的游戏","picUrl":"http://p1.music.126.net/b.jpg","artist":{"id":10557,"name":"张悬"},"publishTime":1341158400000,"size":10}]}}""")
            .parseSearchAlbums()
        assertEquals(1, albums.size)
        assertEquals("张悬", albums[0].artistName)
        val collection = albums[0].toCollection("42")
        assertEquals("netease-album-32311", collection.stableId)
        assertEquals("album-32311", collection.identity.remoteId)
        assertEquals("张悬", collection.subtitle)
        assertEquals(10, collection.count)
        assertEquals("netease.album", collection.payload.format)
        assertEquals("32311", neteaseAlbumId(collection))
    }

    @Test fun cloudSearchPlaylistsKeepOwnershipAndCover() {
        val playlists = JSONObject("""{"result":{"playlists":[
            {"id":100,"name":"我的歌单","coverImgUrl":"http://p1.music.126.net/c.jpg","trackCount":12,"description":null,
             "creator":{"userId":42,"nickname":"我"},"specialType":0},
            {"id":200,"name":"别人的歌单","trackCount":3,"creator":{"userId":43,"nickname":"别人"}}
        ]}}""").parseSearchPlaylists("42")
        assertEquals(2, playlists.size)
        assertTrue(playlists[0].isOwned)
        assertEquals("https://p1.music.126.net/c.jpg", playlists[0].artworkUrl)
        assertFalse(playlists[1].isOwned)
        assertEquals("别人的歌单", playlists[1].title)
    }

    @Test fun artistProfileSongsAndAlbumsParseRealResponseShapes() {
        val profile = JSONObject("""{"artist":{"id":6452,"name":"周杰伦","picUrl":"http://p1.music.126.net/d.jpg","briefDesc":"华语男歌手","musicSize":591,"albumSize":49},"hotSongs":[]}""")
            .parseArtistProfile()
        assertEquals("6452", profile.id)
        assertEquals("华语男歌手", profile.description)
        assertEquals(591, profile.trackCount)
        assertEquals(49, profile.albumCount)

        val songs = JSONObject("""{"songs":[{"id":210049,"name":"千里之外","ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":29597,"name":"依然范特西","picUrl":"http://p1.music.126.net/e.jpg"},"dt":250000,"fee":1,"privilege":{"id":210049,"fee":1,"pl":320000,"fl":0,"st":0}}],"more":true,"total":591}""")
            .parseArtistSongs(false)
        assertEquals(1, songs.size)
        assertEquals("千里之外", songs[0].title)
        assertEquals("29597", songs[0].albumId)
        assertEquals(listOf("6452"), songs[0].artistRefs.map { it.id })

        val albums = JSONObject("""{"hotAlbums":[{"id":29597,"name":"依然范特西","picUrl":"http://p1.music.126.net/e.jpg","artist":{"id":6452,"name":"周杰伦"},"publishTime":1157040000000,"size":10,"description":"专辑简介"}],"more":true}""")
            .parseArtistAlbums()
        assertEquals(1, albums.size)
        assertEquals("依然范特西", albums[0].name)
        assertEquals("周杰伦", albums[0].artistName)
        assertEquals("专辑简介", albums[0].description)
    }

    @Test fun albumDetailAndSimilarSongsUseOldFormatSongs() {
        val (hit, songs) = JSONObject("""{"album":{"id":32311,"name":"神的游戏","picUrl":"http://p1.music.126.net/b.jpg","artist":{"id":10557,"name":"张悬"},"publishTime":1341158400000,"size":10,"description":"简介"},
            "songs":[{"id":1,"name":"玫瑰色的你","ar":[{"id":10557,"name":"张悬"}],"al":{"id":32311,"name":"神的游戏"},"dt":300000,"privilege":{"id":1,"fee":0,"pl":320000,"st":0}}]}""")
            .parseAlbumDetail(false)
        assertEquals("32311", hit.id)
        assertEquals("张悬", hit.artistName)
        assertEquals(1, songs.size)
        assertEquals("32311", songs[0].albumId)

        val similar = JSONObject("""{"songs":[{"id":210049,"name":"千里之外","artists":[{"id":6452,"name":"周杰伦"}],
            "album":{"id":29597,"name":"依然范特西","picUrl":"http://p1.music.126.net/e.jpg"},"duration":250000,"fee":1,
            "privilege":{"id":210049,"fee":1,"pl":0,"fl":0,"st":0,"freeTrialPrivilege":{"resConsumable":false}}}]}""")
            .parseSimilarSongs(false)
        assertEquals(1, similar.size)
        assertEquals("千里之外", similar[0].title)
        assertEquals("依然范特西", similar[0].album)
        assertEquals(250000L, similar[0].durationMs)
        assertEquals("29597", similar[0].albumId)
    }

    @Test fun similarTitleAndRecentPlayUseServiceFields() {
        val similar = JSONObject("""{"songs":[{"id":1,"name":"相似歌曲","artists":[{"id":6452,"name":"周杰伦"}],
            "album":{"id":29597,"name":"专辑"},"duration":250000,"recommendReason":"听了这首歌的人还在听"}]}""")
        assertEquals("听了这首歌的人还在听", similar.similarRecommendationTitle("相似推荐"))

        val recent = JSONObject("""{"data":{"total":2,"list":[
            {"playTime":1710000000000,"data":{"id":210049,"name":"千里之外","artists":[{"id":6452,"name":"周杰伦"}],
             "album":{"id":29597,"name":"依然范特西","picUrl":"http://p1.music.126.net/e.jpg"},"duration":250000,"fee":0,
             "privilege":{"id":210049,"fee":0,"pl":320000,"st":0}}},
            {"playTime":1709999999000,"data":{"id":0,"name":"无效记录"}}
        ]}}""").parseRecentSongList(false)
        assertEquals(1, recent.size)
        assertEquals("210049", recent[0].remoteId())
        assertEquals("依然范特西", recent[0].album)
    }

    @Test fun fmTracksKeepAlgForTrashFeedback() {
        val tracks = JSONObject("""{"data":[{"id":3465069088,"name":"酒千盅 憾无穷","artists":[{"id":131320268,"name":"瀚无穷"}],
            "album":{"id":1,"name":"专辑","picUrl":"http://p1.music.126.net/f.jpg"},"duration":200000,"fee":8,"alg":"itembased"}]}""")
            .parseFmTracks(false)
        assertEquals(1, tracks.size)
        assertEquals("itembased", tracks[0].alg)
        assertEquals("3465069088", tracks[0].track.remoteId())
    }

    @Test fun loggedInNewsongAndHotChartResponsesMapTracksAndPrivilege() {
        val news = JSONObject("""{"code":200,"result":[{"id":3462903358,"type":4,"name":"成全","song":{
            "id":3462903358,"name":"成全","artists":[{"id":12641765,"name":"江辰"}],
            "album":{"id":410612618,"name":"成全","picUrl":"http://p1.music.126.net/n.jpg"},"duration":220753,"fee":8,
            "privilege":{"id":3462903358,"fee":8,"pl":320000,"fl":320000,"st":0}}}]}""").parsePublicRecommendedTracks(false)
        assertEquals(1, news.size)
        assertEquals("3462903358", news[0].remoteId())
        assertEquals("成全", news[0].title)
        assertEquals("江辰", news[0].artists)
        assertEquals("成全", news[0].album)
        assertEquals("410612618", news[0].albumId)
        assertEquals(220753L, news[0].durationMs)
        assertEquals("https://p1.music.126.net/n.jpg", news[0].artworkUrl)
        assertTrue(news[0].playable)
        assertNull(news[0].accessBadge)

        val chart = JSONObject("""{"code":200,"playlist":{"id":3778678,"name":"热歌榜","trackCount":200,"tracks":[
            {"id":2163210456,"name":"两 难","ar":[{"id":49320722,"name":"加木"}],
             "al":{"id":198353564,"name":"两 难","picUrl":"http://p2.music.126.net/h.jpg"},"dt":170000,"fee":8,"st":0}]},
            "privileges":[{"id":2163210456,"fee":8,"pl":320000,"fl":320000,"st":0}]}""").parsePlaylistEmbeddedTracks(false)
        assertEquals(1, chart.size)
        assertEquals("2163210456", chart[0].remoteId())
        assertEquals("两 难", chart[0].title)
        assertEquals("加木", chart[0].artists)
        assertEquals("198353564", chart[0].albumId)
        assertEquals(170000L, chart[0].durationMs)
        assertTrue(chart[0].playable)
        assertNull(chart[0].accessBadge)
    }

    @Test fun albumIdentitySurvivesHostProviderDataRoundTrip() {
        // 宿主把“相关专辑”包成 musicone.provider-data 载荷后再传回音源
        val payload = JSONObject().put("templateEntityId", "32311").put("templateEntityKind", "album")
            .put("templateEntityPayloadFormat", "netease.album").put("templateEntityPayload", JSONObject().put("albumId", "32311").toString())
            .toString()
        val fromHost = SourceCollection(TrackIdentity(NETEASE_SOURCE_ID, null, "album-32311"), "netease-album-32311", "神的游戏",
            payload = SourcePayload("musicone.provider-data", 1, payload))
        assertEquals("32311", neteaseAlbumId(fromHost))

        val byStableIdOnly = SourceCollection(TrackIdentity(NETEASE_SOURCE_ID, null, "32311"), "netease-album-32311", "神的游戏")
        assertEquals("32311", neteaseAlbumId(byStableIdOnly))

        val playlist = SourceCollection(TrackIdentity(NETEASE_SOURCE_ID, null, "123456"), "netease-123456", "普通歌单",
            payload = SourcePayload("netease.playlist", 1, JSONObject().put("id", "netease-123456").toString()))
        assertNull(neteaseAlbumId(playlist))
    }
}

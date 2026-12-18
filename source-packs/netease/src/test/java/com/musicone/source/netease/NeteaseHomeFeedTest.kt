package com.musicone.source.netease

import com.musicone.source.sdk.SourceCursorRequest
import com.musicone.source.sdk.SourceHomeSection
import com.musicone.source.sdk.SourcePayload
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseHomeFeedTest {
    @Test fun homepageBlocksMapToThreeSongShelves() {
        val songs = (1L..10L).associateWith { song(it) }
        val styleCreatives = listOf(
            creative((1L..3L).map { songResource(songs.getValue(it)) }),
            creative((4L..6L).map { songResource(songs.getValue(it)) }),
        )
        val newCreatives = listOf(creative((7L..9L).map { songResource(songs.getValue(it)) }, "新歌"))
        val hotResources = listOf(
            commentResource(songs.getValue(10), "“要温柔又善良，要坚强又发光”"),
            commentResource(songs.getValue(10), "“重复的歌曲评论”"),
            commentResource(songs.getValue(9), "评论九"),
            commentResource(songs.getValue(8), "评论八"),
            commentResource(songs.getValue(7), "评论七"),
            commentResource(songs.getValue(6), "评论六"),
            commentResource(songs.getValue(5), "评论五"),
        )
        val data = JSONObject()
            .put("hasMore", true)
            .put("cursor", "next-page")
            .put("blocks", JSONArray(listOf(
                block("HOMEPAGE_BLOCK_PLAYLIST_RCMD", listOf(creative(listOf(
                    playlistResource("9001", "推荐歌单一"),
                    playlistResource("9002", "推荐歌单二"),
                ))), "推荐歌单"),
                block("HOMEPAGE_BLOCK_STYLE_RCMD", styleCreatives, "猜你喜欢的「欧美」好歌"),
                block("HOMEPAGE_BLOCK_NEW_ALBUM_NEW_SONG", newCreatives, "新歌新碟"),
                block("HOMEPAGE_BLOCK_NEW_HOT_COMMENT", listOf(creative(hotResources)), "热评歌曲"),
            )))

        val page = parseNeteaseHomepage(data, hasVipAccess = false)
        assertEquals("next-page", page.nextCursor)
        assertTrue(page.hasMore)

        val shelves = page.cards.filterIsInstance<NeteaseHomeCard.SongShelf>()
        assertEquals("首屏三个官方货架：猜你喜欢、新歌、热评歌曲",
            listOf("猜你喜欢的「欧美」好歌", "新歌", "热评歌曲"), shelves.map { it.title })
        assertTrue(shelves.all { it.recommendation })
        assertEquals(listOf(3, 3), shelves[0].pages.map { it.size })
        assertEquals(listOf(3), shelves[1].pages.map { it.size })
        assertEquals(listOf("7", "8", "9"), shelves[1].pages.single().map { it.track.remoteId() })
        assertEquals("热评歌曲去重后 6 首，两页各三首", listOf(3, 3), shelves[2].pages.map { it.size })
        assertEquals(listOf("10", "9", "8", "7", "6", "5"), shelves[2].pages.flatten().map { it.track.remoteId() })
        assertTrue(shelves[2].pages.flatten().first().recommendationTitle.contains("要温柔又善良"))

        val playlists = page.cards.filterIsInstance<NeteaseHomeCard.Playlist>()
        assertEquals(2, playlists.size)
        assertEquals("推荐歌单", playlists.first().playlist.subtitle)
        assertEquals("https://p1.music.126.net/p9001.jpg", playlists.first().playlist.artworkUrl)

        val songsCards = page.cards.filter { it is NeteaseHomeCard.Song || it is NeteaseHomeCard.SongGroup }
        assertEquals("首屏不再夹单曲卡或三首组卡", emptyList<NeteaseHomeCard>(), songsCards)
    }

    @Test fun homepagePlaylistCardsStayFewAndRegularShelvesNeedThreeSongs() {
        val songs = (1L..20L).associateWith { song(it) }
        val playlistResources = (1..8).map { playlistResource("90$it", "歌单$it") }
        val data = JSONObject()
            .put("blocks", JSONArray(listOf(
                block("HOMEPAGE_BLOCK_PLAYLIST_RCMD", listOf(creative(playlistResources)), "推荐歌单"),
                block("HOMEPAGE_BLOCK_MGC_PLAYLIST", listOf(creative(listOf(playlistResource("9101", "精选歌单")))), "精选歌单"),
                block("HOMEPAGE_BLOCK_OFFICIAL_PLAYLIST", listOf(creative(listOf(playlistResource("9201", "官方歌单")))), "官方歌单"),
                block("HOMEPAGE_BLOCK_STYLE_RCMD", listOf(
                    creative(listOf(songResource(songs.getValue(1)), songResource(songs.getValue(2)))), // 不足三首：丢弃
                    creative(listOf(songResource(songs.getValue(3)), songResource(songs.getValue(4)), songResource(songs.getValue(5)))),
                ), "猜你喜欢"),
            )))

        val page = parseNeteaseHomepage(data)
        val playlists = page.cards.filterIsInstance<NeteaseHomeCard.Playlist>()
        assertEquals("歌单卡最多三张且只取推荐歌单区块", listOf("歌单1", "歌单2", "歌单3"), playlists.map { it.playlist.title })
        val shelf = page.cards.filterIsInstance<NeteaseHomeCard.SongShelf>().single()
        assertEquals("每页固定三首，不足三首的 creative 不展示", listOf(3), shelf.pages.map { it.size })
        assertEquals(listOf("3", "4", "5"), shelf.pages.single().map { it.track.remoteId() })
    }

    @Test fun unlimitedFlowResourcesMapToSongCardsAndKeepLoadingFlag() {
        val resources = listOf(
            JSONObject()
                .put("resourceType", "song")
                .put("resourceId", 11)
                .put("mainTitle", JSONObject().put("title", "根据你喜欢的歌曲推荐"))
                .put("songData", song(11)),
            JSONObject()
                .put("resourceType", "song")
                .put("resourceId", 12)
                .put("subTitle", JSONObject().put("title", "为你精选"))
                .put("resourceInfoList", JSONArray().put(JSONObject().put("song", song(12)))),
            JSONObject()
                .put("resourceType", "LYRIC")
                .put("resourceId", 13)
                .put("mainTitle", JSONObject().put("title", "无歌曲数据的资源应跳过")),
            JSONObject()
                .put("resourceType", "song")
                .put("resourceId", 11)
                .put("mainTitle", JSONObject().put("title", "重复歌曲应去重"))
                .put("songData", song(11)),
        )
        val data = JSONObject()
            .put("hasMore", true)
            .put("resources", JSONArray(resources))

        val page = parseNeteaseFlowPage(data)
        assertEquals(listOf("11", "12"), page.cards.map { (it as NeteaseHomeCard.Song).track.remoteId() })
        assertEquals("根据你喜欢的歌曲推荐", (page.cards[0] as NeteaseHomeCard.Song).recommendationTitle)
        assertEquals("为你精选", (page.cards[1] as NeteaseHomeCard.Song).recommendationTitle)
        assertTrue(page.hasMore)
        assertNull(page.nextCursor)

        val last = parseNeteaseFlowPage(JSONObject().put("hasMore", false).put("resources", JSONArray(listOf(resources[0]))))
        assertFalse(last.hasMore)
    }

    @Test fun unlimitedFlowPlaylistResourceMapsToPlaylistCard() {
        val playlist = JSONObject()
            .put("resourceType", "PLAYLIST")
            .put("resourceId", 3234153441L)
            .put("coverImageUrl", "http://p1.music.126.net/p3234153441.jpg")
            .put("mainTitle", JSONObject().put("title", "City pop 歌单"))
            .put("subTitle", JSONObject().put("title", "霓虹都市的泡沫狂欢"))
            .put("resourceInfoList", JSONArray().put(JSONObject().put("songData", song(21))))
        val lyric = JSONObject()
            .put("resourceType", "LYRIC")
            .put("resourceId", 22)
            .put("mainTitle", JSONObject().put("title", "歌曲22"))
            .put("subTitle", JSONObject().put("title", "歌手"))
            .put("songData", song(22))
        val data = JSONObject().put("hasMore", true).put("resources", JSONArray(listOf(playlist, lyric)))

        val page = parseNeteaseFlowPage(data)
        val playlistCard = page.cards[0] as NeteaseHomeCard.Playlist
        assertEquals("netease-3234153441", playlistCard.playlist.id)
        assertEquals("City pop 歌单", playlistCard.playlist.title)
        assertEquals("霓虹都市的泡沫狂欢", playlistCard.playlist.subtitle)
        assertEquals("https://p1.music.126.net/p3234153441.jpg", playlistCard.playlist.artworkUrl)
        val songCard = page.cards[1] as NeteaseHomeCard.Song
        assertEquals("22", songCard.track.remoteId())
        assertEquals("标题与歌曲本身重复时不当作推荐语", "", songCard.recommendationTitle)
    }

    @Test fun pagerDeduplicatesAndKeepsBufferedCursor() = runBlocking {
        var calls = 0
        val loader = NeteaseHomePageLoader { _, _ ->
            calls++
            if (calls == 1) {
                NeteaseHomePage((1L..5L).map { card(it) }, nextCursor = null, hasMore = true)
            } else {
                NeteaseHomePage(listOf(card(5), card(6), card(7)), nextCursor = null, hasMore = false)
            }
        }
        val feed = NeteaseHomeFeed { NeteaseHomePager(loader) }

        val first = feed.next(SourceCursorRequest(null, 3), "cookie")
        assertEquals(listOf("song:1", "song:2", "song:3"), first.items.map { it.key })
        assertNotNull(first.nextCursor)
        assertTrue(feed.hasBufferedItems(first.nextCursor!!))

        val second = feed.next(SourceCursorRequest(first.nextCursor, 3), "cookie")
        assertEquals(listOf("song:4", "song:5", "song:6"), second.items.map { it.key })
        assertEquals(2, calls)
        assertNotNull(second.nextCursor)

        val third = feed.next(SourceCursorRequest(second.nextCursor, 3), "cookie")
        assertEquals(listOf("song:7"), third.items.map { it.key })
        assertNull("货架耗尽后结束本次会话", third.nextCursor)
    }

    @Test fun officialShelvesMergeAndRemainLimitedToThree() {
        val section = SourceHomeSection("netease-home-shelf-x", "猜你喜欢",
            payload = SourcePayload("musicone.home-section", 1,
                JSONObject().put("layout", "track-shelf").put("recommendation", true).toString()))
        val presentation = neteaseHomePresentation(section)
        assertTrue(presentation.mergePages)
        assertTrue(presentation.recommendation)
        assertEquals("netease-official-recommendations", presentation.groupId)
        assertEquals(NETEASE_OFFICIAL_RECOMMENDATION_LIMIT, presentation.groupLimit)

        val flowShelf = section.copy(payload = SourcePayload("musicone.home-section", 1,
            JSONObject().put("layout", "track-shelf").put("recommendation", false).toString()))
        assertTrue(neteaseHomePresentation(flowShelf).mergePages)
        assertFalse(neteaseHomePresentation(flowShelf).recommendation)
        assertNull(neteaseHomePresentation(flowShelf).groupId)

        val collection = section.copy(payload = SourcePayload("musicone.home-section", 1,
            JSONObject().put("layout", "collection-card").toString()))
        assertFalse(neteaseHomePresentation(collection).mergePages)
    }

    @Test fun loggedInNewsongAndHotChartShelvesUseTenPagesOfThree() {
        val tracks = (1L..30L).map { track(it) }
        val news = neteaseNewSongShelf(tracks)!!
        assertEquals(NETEASE_NEW_SONG_SHELF_ID, news.shelfId)
        assertEquals("推荐新歌", news.title)
        assertTrue(news.recommendation)
        assertEquals(List(10) { 3 }, news.pages.map { it.size })
        assertEquals((1L..30L).map { it.toString() }, news.pages.flatten().map { it.track.remoteId() })
        assertTrue(news.pages.flatten().all { it.recommendationTitle.isEmpty() })

        val hot = neteaseHotChartShelf(tracks.reversed())!!
        assertEquals(NETEASE_HOT_CHART_SHELF_ID, hot.shelfId)
        assertEquals("热歌榜", hot.title)
        assertTrue(hot.recommendation)
        assertEquals(List(10) { 3 }, hot.pages.map { it.size })
        assertEquals("30", hot.pages.first().first().track.remoteId())
        assertNotEquals("推荐新歌与热歌榜必须是两个不同货架", news.key, hot.key)

        val withDuplicate = listOf(track(1), track(1), track(2), track(3), track(4))
        assertEquals("重复歌曲去掉，尾部不足三首的页不要",
            listOf("1", "2", "3"), neteaseNewSongShelf(withDuplicate)!!.pages.single().map { it.track.remoteId() })
        assertNull(neteaseHotChartShelf(tracks.take(2)))
        assertNull(neteaseNewSongShelf(emptyList()))
    }

    @Test fun loggedInSupplementAddsMissingOfficialShelvesWithinLimit() {
        val style = NeteaseHomeCard.SongShelf("style-x", "猜你喜欢",
            listOf(listOf(NeteaseHomeSong(track(1)))), recommendation = true)
        var newsCalls = 0
        var hotCalls = 0
        val extra = supplementNeteaseOfficialShelves(
            existing = listOf(style),
            loadNewSongs = { newsCalls++; (1L..6L).map(::track) },
            loadHotChart = { hotCalls++; (11L..16L).map(::track) },
        )
        assertEquals("猜你喜欢之外补推荐新歌和热歌榜", listOf(NETEASE_NEW_SONG_SHELF_ID, NETEASE_HOT_CHART_SHELF_ID), extra.map { it.shelfId })
        assertEquals(1, newsCalls)
        assertEquals(1, hotCalls)
        assertTrue(extra.all { it.recommendation && it.pages.size == 2 })

        newsCalls = 0
        hotCalls = 0
        assertTrue("已有三个官方货架时不再补",
            supplementNeteaseOfficialShelves(listOf(style) + extra, { newsCalls++; emptyList() }, { hotCalls++; emptyList() }).isEmpty())
        assertEquals(0, newsCalls)
        assertEquals(0, hotCalls)

        val partial = supplementNeteaseOfficialShelves(
            existing = listOf(style),
            loadNewSongs = { throw IllegalStateException("推荐新歌接口失败") },
            loadHotChart = { (11L..16L).map(::track) },
        )
        assertEquals("推荐新歌失败不影响热歌榜", listOf(NETEASE_HOT_CHART_SHELF_ID), partial.map { it.shelfId })

        val anonNewSong = NeteaseHomeCard.SongShelf("newsong", "新歌",
            listOf(listOf(NeteaseHomeSong(track(1)))), recommendation = true)
        hotCalls = 0
        val onlyHot = supplementNeteaseOfficialShelves(
            existing = listOf(style, anonNewSong),
            loadNewSongs = { throw AssertionError("已有新歌货架时不该再取推荐新歌") },
            loadHotChart = { hotCalls++; (21L..23L).map(::track) },
        )
        assertEquals(listOf(NETEASE_HOT_CHART_SHELF_ID), onlyHot.map { it.shelfId })
        assertEquals(1, hotCalls)
    }

    private fun track(id: Long) = NeteaseTrack(
        id = "netease-$id", source = NeteaseOrigin.NETEASE, title = "歌曲$id", artists = "歌手", album = "专辑$id",
        durationMs = 200_000, artworkStart = 0, artworkEnd = 0, artworkMark = "歌", previewUrl = "",
    )

    private fun song(id: Long) = JSONObject()
        .put("id", id)
        .put("name", "歌曲$id")
        .put("artists", JSONArray().put(JSONObject().put("id", 99).put("name", "歌手")))
        .put("album", JSONObject().put("id", 77).put("name", "专辑").put("picUrl", "http://p1.music.126.net/a.jpg"))
        .put("duration", 200_000)
        .put("fee", 0)

    private fun songResource(song: JSONObject) = JSONObject()
        .put("resourceType", "song")
        .put("resourceId", song.getLong("id").toString())
        .put("resourceExtInfo", JSONObject()
            .put("songData", song)
            .put("songPrivilege", JSONObject().put("id", song.getLong("id")).put("fee", 0).put("pl", 320000).put("st", 0)))

    private fun commentResource(song: JSONObject, comment: String) = songResource(song)
        .put("uiElement", JSONObject().put("mainTitle", JSONObject().put("titleDesc", comment)))

    private fun playlistResource(id: String, title: String) = JSONObject()
        .put("resourceType", "list")
        .put("resourceId", id)
        .put("uiElement", JSONObject()
            .put("mainTitle", JSONObject().put("title", title))
            .put("image", JSONObject().put("imageUrl", "http://p1.music.126.net/p$id.jpg")))

    private fun creative(resources: List<JSONObject>, title: String? = null): JSONObject = JSONObject()
        .put("resources", JSONArray(resources))
        .also { value -> if (!title.isNullOrBlank()) value.put("uiElement", JSONObject().put("mainTitle", JSONObject().put("title", title))) }

    private fun block(code: String, creatives: List<JSONObject>, title: String = "") = JSONObject()
        .put("blockCode", code)
        .put("uiElement", JSONObject().put("subTitle", JSONObject().put("title", title)))
        .put("creatives", JSONArray(creatives))

    private fun card(id: Long) = NeteaseHomeCard.Song(
        NeteaseTrack(id = "netease-$id", source = NeteaseOrigin.NETEASE, title = "歌曲$id", artists = "歌手", album = "",
            durationMs = 1000, artworkStart = 0, artworkEnd = 0, artworkMark = "歌", previewUrl = ""),
        "推荐",
    )
}

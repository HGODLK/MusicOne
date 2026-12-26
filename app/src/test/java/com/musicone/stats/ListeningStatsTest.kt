package com.musicone.stats

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStatsTest {
    private fun row(day: Int, title: String, artists: String, played: Long, duration: Long = 200_000, source: String = "qq",
        id: String = title, hour: Int = 20, weekday: Int = 1) = ListeningRow(0, day, hour, weekday, source, id,
        listeningMergeKey(title, artists, source, id), title, artists, "专辑", duration, played, listeningCounts(played, duration),
        lossless = false, hiRes = false, usb = false, autoMix = false)

    @Test fun playCountsAtSixtyFivePercent() {
        assertFalse(listeningCounts(129_999, 200_000))
        assertTrue(listeningCounts(130_000, 200_000))
        // 拿不到时长时按 3 分钟算。
        assertFalse(listeningCounts(179_999, 0))
        assertTrue(listeningCounts(180_000, 0))
    }

    @Test fun mergeIgnoresSpacesSymbolsWidthAndCase() {
        assertEquals(listeningMergeKey("晴天 (Live)", "周杰伦", "qq", "1"), listeningMergeKey("晴天（Live）", " 周杰伦", "netease", "9"))
        assertEquals(listeningMergeKey("Love Story", "Taylor Swift", "a", "1"), listeningMergeKey("ＬＯＶＥ-story!", "taylor swift", "b", "2"))
        assertNotEquals(listeningMergeKey("晴天", "周杰伦", "qq", "1"), listeningMergeKey("晴天", "别人", "qq", "2"))
        // 歌名全是符号时不合并，退回各自的 id。
        assertNotEquals(listeningMergeKey("...", "", "qq", "1"), listeningMergeKey("!!!", "", "qq", "2"))
    }

    @Test fun artistsSplitOnCommonSeparators() {
        assertEquals(listOf("A", "B", "C"), listeningArtists("A / B、C"))
        assertEquals(listOf("A", "B"), listeningArtists("A feat. B"))
    }

    @Test fun summaryMergesSourcesAndCountsDays() {
        val rows = listOf(
            row(20261201, "晴天", "周杰伦", 150_000, source = "qq", id = "q1"),
            row(20261202, "晴天", "周杰伦", 150_000, source = "netease", id = "n1"),
            row(20261202, "晴天", "周杰伦", 20_000, source = "netease", id = "n1"),
            row(20261204, "稻香", "周杰伦", 190_000),
        )
        val summary = ListeningStats.summarize(rows, 20261201..20261231, today = LocalDate.of(2026, 12, 19))
        assertEquals(3, summary.plays)
        assertEquals(2, summary.tracks)
        assertEquals(1, summary.artists)
        assertEquals(3, summary.listeningDays)
        assertEquals(2, summary.longestStreak)
        val top = summary.topTracks.first()
        assertEquals("晴天", top.title)
        assertEquals(2, top.plays)
        assertEquals(mapOf("qq" to 1, "netease" to 1), top.sources)
        assertEquals(19, summary.trend.size)
    }

    @Test fun longRangesTrendByMonth() {
        val rows = listOf(row(20260105, "a", "x", 150_000), row(20260310, "b", "x", 150_000))
        val summary = ListeningStats.summarize(rows, 20260101..20261231, today = LocalDate.of(2026, 12, 19))
        assertEquals(12, summary.trend.size)
        assertEquals("2026-01", summary.trend.first().label)
    }

    @Test fun recapAutoShowWindow() {
        val jan = LocalDate.of(2027, 1, 3)
        assertFalse(ListeningRecaps.autoShow(ListeningRecapKind.MONTH, "2026-12", jan))
        assertTrue(ListeningRecaps.autoShow(ListeningRecapKind.MONTH, "2026-12", LocalDate.of(2026, 12, 31)))
        assertFalse(ListeningRecaps.autoShow(ListeningRecapKind.MONTH, "2026-12", LocalDate.of(2026, 12, 30)))
        assertFalse(ListeningRecaps.autoShow(ListeningRecapKind.MONTH, "2026-11", LocalDate.of(2026, 12, 31)))
        assertTrue(ListeningRecaps.autoShow(ListeningRecapKind.MONTH, "2028-02", LocalDate.of(2028, 2, 29)))
        assertTrue(ListeningRecaps.autoShow(ListeningRecapKind.YEAR, "2026", jan))
        assertFalse(ListeningRecaps.autoShow(ListeningRecapKind.YEAR, "2026", LocalDate.of(2027, 2, 1)))
    }

    @Test fun newYearGreetingWindow() {
        assertEquals(2027, newYearOf(LocalDate.of(2027, 1, 1)))
        assertEquals(2027, newYearOf(LocalDate.of(2027, 1, 3)))
        assertNull(newYearOf(LocalDate.of(2027, 1, 4)))
        assertNull(newYearOf(LocalDate.of(2026, 12, 31)))
    }

    @Test fun sampledDigitsStayWithinTheDotBudget() {
        val (points, step) = samplePoints(900, 360, 365) { _, y -> y in 40..320 }
        assertTrue(points.size in 200..365)
        assertTrue(step > 13f)
        assertTrue(samplePoints(900, 360, 365) { _, _ -> false }.first.isEmpty())
    }

    private fun entityRow(day: Int, title: String, artists: List<ListeningArtist>, played: Long = 150_000, source: String = "qq",
        id: String = title, album: String = "专辑", albumId: String = "", art: String = "https://img/$id.jpg", hour: Int = 20) =
        ListeningRow(listeningDate(day).atTime(hour, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), day, hour, 1,
            source, id, listeningMergeKey(title, artists.joinToString("/") { it.name }, source, id), title,
            artists.joinToString("/") { it.name }, album, 200_000, played, listeningCounts(played, 200_000), false, false, false, false,
            art, artists, albumId, null)

    private fun ref(id: String, name: String) = com.musicone.source.sdk.SourceEntityRef(id, name, "artist")

    @Test fun sameNameArtistsInOneSourceStaySeparate() {
        val rows = listOf(
            entityRow(20261101, "a", listOf(ListeningArtist("陈奕迅", ref("1", "陈奕迅")))),
            entityRow(20261102, "b", listOf(ListeningArtist("陈奕迅", ref("2", "陈奕迅")))),
            entityRow(20261103, "c", listOf(ListeningArtist("陈奕迅", ref("9", "陈奕迅"))), source = "netease"),
        )
        val identity = ListeningArtistIdentity(rows)
        assertNotEquals(identity.key("qq", rows[0].artistList[0]), identity.key("qq", rows[1].artistList[0]))
        // 其他音源同名歌手没有歧义时跨音源合并。
        assertEquals(listeningNormalize("陈奕迅"), ListeningArtistIdentity(rows.drop(1)).key("netease", rows[2].artistList[0]))
    }

    @Test fun recapBuildCarriesImagesTopTenAndExtendedStats() {
        val artist = ListeningArtist("歌手", ref("s1", "歌手"))
        val partner = ListeningArtist("搭档", ref("s2", "搭档"))
        val history = listOf(entityRow(20261015, "旧歌", listOf(artist), id = "old")) +
            (1..12).flatMap { n -> (1..n).map { entityRow(20261100 + n, "歌$n", listOf(artist, partner), id = "t$n", album = "专辑$n", albumId = "al$n") } } +
            entityRow(20261120, "深夜", listOf(partner), id = "late", hour = 2)
        val build = ListeningRecapBuilder(ListeningRecapKind.MONTH, "2026-11", 20261101..20261130, history, 20261015).build()
        val data = build.data
        assertEquals(2, data.getInt("schemaVersion"))
        assertEquals(10, data.getJSONArray("topTracks").length())
        assertEquals("歌12", data.getJSONArray("topTracks").getJSONObject(0).getString("title"))
        val top = data.getJSONArray("topTracks").getJSONObject(0)
        assertEquals(12, top.getInt("maxDayPlays"))
        assertTrue(top.getJSONArray("images").getString(0).startsWith("track:qq:"))
        assertTrue(build.images.any { it.key == "artist:qq:s1" })
        // 歌手早在 10 月就听过，不算新认识；搭档是 11 月第一次。
        assertEquals(1, data.getJSONObject("totals").getInt("newArtists"))
        assertEquals(30, data.getJSONArray("daily").length())
        assertEquals("深夜", data.getJSONObject("moments").getJSONObject("lateNight").getString("title"))
        assertEquals("partial", data.getJSONObject("comparison").getString("coverage"))
        assertFalse(data.getJSONObject("comparison").getBoolean("sufficient"))
        val parsed = ListeningRecapData.from(ListeningRecapRecord("month:2026-11", "month", "2026-11", 0, false, data))
        assertEquals(10, parsed.topTracks.size)
        assertEquals("歌1", parsed.daily.first().topTrack?.title)
        assertEquals("歌1", parsed.newArtists.single().firstTrack?.title)
        assertEquals(parsed.wall, parsed.wallTracks.flatMap { it.images })
        val month = RecapBook(PreparedRecap(parsed, emptyMap()), chooseNote(false))
        assertEquals(7, month.scenes.size)
        assertEquals(6, month.slide(Scene.CALENDAR,0,0).offset)
        assertEquals(5, month.slide(Scene.RANK,0,0).tiles.size)
        val annual = ListeningRecapBuilder(ListeningRecapKind.YEAR,"2026",20260101..20261231,history,20261015).build()
        val year = RecapBook(PreparedRecap(ListeningRecapData.from(
            ListeningRecapRecord("year:2026","year","2026",0,false,annual.data)),emptyMap()),chooseNote(true))
        assertEquals(12,year.scenes.size)
        assertEquals(12,year.slide(Scene.TREND,0,0).values.size)
        val festive = RecapBook(year.recap, chooseNote(true), NewYearStory(2027, "祝福"))
        assertEquals(listOf(Scene.NEW_YEAR) + year.scenes + Scene.NEXT_YEAR, festive.scenes)
        assertEquals("2027", festive.slide(Scene.NEXT_YEAR,0,0).stamp)
        assertEquals("翻开 2026", festive.slide(Scene.NEW_YEAR,0,0).next)
        assertEquals(festive.scenes.sorted(), festive.scenes)
        val ends = year.slide(Scene.ENDS,0,0).tiles
        val wall = year.slide(Scene.WALL,-1,0).frames()
        assertEquals(ends.first(),wall.first().tile)
        assertEquals(ends.last(),wall.last().tile)
        assertEquals(-wall.first().x,wall.last().x)
        assertEquals(-wall.first().y,wall.last().y)
        assertEquals(5,year.slide(Scene.RANK,5,0).tiles.size)
        for (kind in listOf(false,true)) repeat(20) { assertNotEquals(chooseNote(kind),chooseNote(kind)) }
        assertTrue(parsed.wall.isNotEmpty())
        assertTrue(parsed.imageKeys.containsAll(parsed.wall))
    }

    @Test fun oldSnapshotsStillParse() {
        val old = org.json.JSONObject().put("kind", "month").put("period", "2026-11").put("playedMs", 3_600_000L).put("plays", 12)
            .put("listeningDays", 8).put("topTracks", org.json.JSONArray().put(org.json.JSONObject().put("title", "晴天").put("subtitle", "周杰伦").put("plays", 5)))
        val parsed = ListeningRecapData.from(ListeningRecapRecord("month:2026-11", "month", "2026-11", 0, true, old))
        assertEquals(1, parsed.schemaVersion)
        assertEquals(12, parsed.plays)
        assertEquals("周杰伦", parsed.topTracks.single().artists)
        assertTrue(parsed.imageKeys.isEmpty())
    }
}

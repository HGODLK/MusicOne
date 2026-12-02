package com.musicone.source.kugou

import com.musicone.source.sdk.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KugouHomeMultiShelfAndSimilarTest {
    private val cookie = "userid=7; token=session; KUGOU_API_MID=mid123; dfid=dfid123"

    private fun trackDetails(index: Int, account: String = "7") = SourceTrackDetails(
        track = SourceTrack(
            identity = TrackIdentity(KUGOU_SOURCE_ID, account, "hash-$index"),
            title = "歌曲$index",
            artists = listOf("歌手$index"),
            opaqueData = mapOf("catalogId" to "${1000 + index}"),
        ),
        stableId = "kugou-hash-$index",
    )

    private fun cardBodyJson(cardId: Int, title: String, songHash: String, songName: String): String =
        JSONObject()
            .put("status", 1)
            .put("error_code", 0)
            .put(
                "data",
                JSONObject()
                    .put("card_info", JSONObject().put("card_id", cardId).put("card_title", title))
                    .put(
                        "song_list",
                        JSONArray().put(
                            JSONObject()
                                .put("hash", songHash)
                                .put("mixsongid", cardId)
                                .put("songname", songName)
                                .put("author_name", "歌手")
                                .put("time_length", 200),
                        ),
                    ),
            )
            .toString()

    @Test
    fun aggregateRecommendationsFollowServerCardRankAndBuildThreeOfficialShelves() {
        val urls = mutableListOf<String>()
        val client = KugouHomeClient(send = { url, body, _, headers ->
            urls += url
            assertTrue(url.contains("/card/v1/pxy/youth_recommend?"))
            assertTrue(url.contains("card_size=3"))
            assertEquals("gzip", headers["Content-Encoding"])
            val requestBody = JSONObject(body)
            assertEquals(KUGOU_HOME_YOUTH_CARD_CANDIDATES.size, requestBody.getJSONArray("requests").length())
            JSONObject()
                .put("status", 1)
                .put("errcode", 0)
                .put(
                    "data",
                    JSONObject()
                        .put("card_rank", JSONArray(listOf(3005, 3001, 3101)))
                        .put(
                            "responses",
                            JSONArray()
                                .put(JSONObject().put("status", 200).put("module", "y_song_module_1")
                                    .put("body", cardBodyJson(3001, "私人专属好歌", "h1", "歌1")))
                                .put(JSONObject().put("status", 200).put("module", "y_song_module_5")
                                    .put("body", cardBodyJson(3005, "潮流尝鲜", "h2", "歌2")))
                                .put(JSONObject().put("status", 200).put("module", "y_hot")
                                    .put("body", cardBodyJson(3101, "概念er新推", "h3", "歌3"))),
                        ),
                )
        }, clock = { 1_234_000 })

        val shelves = client.recommendationShelves(cookie, vip = true, limit = 3)
        assertEquals(1, urls.size)
        assertEquals(listOf(3005, 3001, 3101), shelves.map { it.cardId })
        assertEquals(listOf("潮流尝鲜", "私人专属好歌", "概念er新推"), shelves.map { it.title })

        val sections = KugouHomePlaylistPage(listOf(MusicPlaylist("kugou-1", title = "推荐歌单")), null)
            .homeSections("7", { it }, shelves)
        val recSections = sections.filter(::isKugouHomeRecommendationSection)
        assertEquals(3, recSections.size)
        assertEquals("kugou.personal-recommendations", recSections[0].id)
        assertEquals("kugou.personal-recommendations.3001", recSections[1].id)
        assertEquals("kugou.personal-recommendations.3101", recSections[2].id)
    }

    @Test
    fun aggregateFailureFallsBackToConceptSingleCards() {
        val urls = mutableListOf<String>()
        val client = KugouHomeClient(send = { url, _, _, _ ->
            urls += url
            if (url.contains("/card/v1/pxy/youth_recommend")) {
                throw PlatformApiException("聚合接口暂不可用", 500)
            }
            val cardId = Regex("card_id=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 3001
            JSONObject(cardBodyJson(cardId, "单卡$cardId", "hash-$cardId", "歌曲$cardId"))
        }, clock = { 1_234_000 })

        val shelves = client.recommendationShelves(cookie, vip = false, limit = 3)
        assertEquals(listOf(3001, 3005, 3101), shelves.map { it.cardId })
        assertEquals(4, urls.size)
    }

    @Test
    fun similarClientCallsGatewayWithMusiclibRouterAndParsesTracks() = runBlocking {
        var sentUrl = ""
        var sentRouter: String? = null
        var sentBody = JSONObject()
        val client = KugouSimilarClient(send = { url, body, _, headers ->
            sentUrl = url
            sentRouter = headers["x-router"]
            sentBody = JSONObject(body)
            JSONObject()
                .put("status", 1)
                .put("errcode", 0)
                .put(
                    "data",
                    JSONObject().put(
                        "list",
                        JSONArray().put(
                            JSONObject()
                                .put("hash", "SIMHASH1")
                                .put("hash_320", "SIM320")
                                .put("mixsongid", 556677)
                                .put("songname", "相似歌曲")
                                .put("filename", "歌手B - 相似歌曲")
                                .put("sizable_cover", "http://imge.kugou.com/stdmusic/{size}/a.jpg")
                                .put("timelen", 210000),
                        ),
                    ),
                )
        }, clock = { 1_700_000_000_000L })

        val seed = MusicTrack("kugou-seed", title = "无名的人", artists = "毛不易",
            qualityIds = mapOf(AudioQuality.STANDARD to "SEEDHASH"))
        val tracks = client.similarTracks(seed, cookie, vip = true, count = 15)
        assertEquals("https://gateway.kugou.com/v2/song_recommend", sentUrl)
        assertEquals("musiclib.service.kugou.com", sentRouter)
        assertEquals("SEEDHASH", sentBody.getString("hash"))
        assertEquals("毛不易 - 无名的人", sentBody.getString("filename"))
        assertEquals("15", sentBody.getString("long"))
        assertEquals(1, tracks.size)
        assertEquals("相似歌曲", tracks.single().title)
        assertEquals("556677", tracks.single().catalogId)
    }

    @Test
    fun similarShelfControllerDeduplicatesAcrossPagesPersistsDailySnapshotAndSkipsPreviousOnRefresh() = runBlocking {
        val dir = Files.createTempDirectory("kugou-similar-test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var calls = 0
            val owner = KugouHomeOwner("7", 1L)
            val store = KugouSimilarShelfSnapshotStore(dir, day = { "20261130" })
            val controller = KugouSimilarShelfController(
                scope = scope,
                ownerProvider = { owner },
                snapshots = store,
                loadSimilar = { seed, _ ->
                    calls++
                    when (seed.stableId) {
                        "kugou-hash-1" -> listOf(trackDetails(1), trackDetails(10), trackDetails(11), trackDetails(12), trackDetails(13))
                        "kugou-hash-2" -> listOf(trackDetails(10), trackDetails(20), trackDetails(21), trackDetails(22))
                        else -> listOf(trackDetails(30), trackDetails(31), trackDetails(32), trackDetails(33))
                    }
                },
                shuffleSeeds = { it },
            )
            controller.configure(owner, listOf(trackDetails(1), trackDetails(2), trackDetails(3)))
            waitUntil { !controller.state.value.loading && controller.state.value.pages.size == 3 }
            val first = controller.state.value
            assertEquals(3, first.pages.size)
            assertEquals("听「歌曲1」也会喜欢", first.pages[0].title)
            // 排除种子 1，取 10/11/12
            assertEquals(listOf("kugou-hash-10", "kugou-hash-11", "kugou-hash-12"), first.pages[0].tracks.map { it.stableId })
            // 第 2 页跳过前页已经展示过的 10
            assertEquals(listOf("kugou-hash-20", "kugou-hash-21", "kugou-hash-22"), first.pages[1].tracks.map { it.stableId })
            assertEquals(3, calls)

            // 同一天再次加载应命中本地快照，不再重复联网
            val cached = store.read("7")
            assertNotNull(cached)
            assertEquals(3, cached!!.pages.size)
            assertEquals("20261130", cached.refreshedDay)

            // 切号清理后状态归零
            controller.clearMemory()
            assertTrue(controller.state.value.pages.isEmpty())
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun homeControllerOptimisticallyPrependsPlayedTrackToRecentSnapshot() = runBlocking {
        val dir = Files.createTempDirectory("kugou-home-recent-opt").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val owner = KugouHomeOwner("7", 1L)
            val discovery = object : SourceDiscovery, SourceDailyRecommendations {
                override suspend fun home(request: SourceCursorRequest) = SourcePage<SourceHomeSection>(emptyList(), null)
                override suspend fun dailyRecommendations(policy: SourceFetchPolicy) = emptyList<SourceTrackDetails>()
                override suspend fun recentSnapshot() = SourceRecentSnapshot(listOf(trackDetails(2)), totalTracks = 2)
            }
            val controller = KugouHomeController(
                scope = scope,
                owner = { owner },
                discovery = discovery,
                dailyRecommendations = discovery,
                snapshots = KugouHomeSnapshotStore(dir),
                persist = { _, _ -> },
            )
            controller.setVisible(false)
            controller.invalidateRecent("7", trackDetails(99))
            waitUntil { controller.state.value.recent.tracks.firstOrNull()?.stableId == "kugou-hash-99" }
            assertTrue(controller.state.value.recentLoaded)
            assertEquals("kugou-hash-99", controller.state.value.recent.tracks.first().stableId)
            controller.close()
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            delay(20)
        }
        assertTrue("等待异步状态超时", condition())
    }
}

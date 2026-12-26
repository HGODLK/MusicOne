package com.musicone.source.netease

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseRadioQueueTest {
    private var fmNext = 100_000L
    private val seeds = mutableListOf<String?>()
    private var fmCalls = 0

    private fun song(id: Long) = NeteaseFmTrack(JSONObject().put("id", id).put("name", "歌$id")
        .put("privilege", JSONObject().put("st", 0).put("pl", 320000).put("fl", 320000).put("fee", 0)).toMusicTrack(), "alg")
    private fun fm(): List<NeteaseFmTrack> { fmCalls++; return List(3) { song(fmNext++) } }
    private fun batches(vararg values: LongRange): suspend (String?) -> List<NeteaseFmTrack> {
        val left = values.toMutableList()
        return { seed -> seeds += seed; left.removeFirstOrNull()?.map(::song).orEmpty() }
    }
    private fun ids(tracks: List<NeteaseFmTrack>) = tracks.map { it.track.remoteId().toLong() }

    /** 按宿主的取法：每次最多翻四页，排除放过的歌，只取走需要的几首。 */
    private suspend fun NeteaseRadioQueue.playAsHost(total: Int, heart: (Int) -> Boolean = { true }): List<Long> {
        val seen = linkedSetOf<Long>()
        var offset = 0
        while (seen.size < total) {
            val need = if (seen.isEmpty()) 6 else 1
            val got = linkedSetOf<Long>()
            var page = 0
            while (page++ < 4 && got.size < need) {
                val window = ids(window(offset, heart(seen.size)))
                if (window.isNotEmpty()) offset++
                got += window.filter { it !in seen }
            }
            assertTrue("放到第 ${seen.size} 首时断了", got.isNotEmpty())
            seen += got.take(need)
        }
        return seen.toList()
    }

    @Test fun heartSongsAllPlayInOrderThenContinueWithFm() = runBlocking {
        val queue = NeteaseRadioQueue(batches(1L..30L, 25L..45L, 40L..48L, 46L..50L), ::fm)
        val played = queue.playAsHost(80)
        assertEquals((1L..50L).toList(), played.take(50))
        assertEquals((100_000L until 100_030L).toList(), played.drop(50))
        assertEquals("首批随机起点，之后接着上一批最后一首", listOf(null, "30", "45", "48"), seeds)
    }

    @Test fun fmOnlyNeverAsksForHeartMode() = runBlocking {
        val queue = NeteaseRadioQueue(batches(1L..30L), ::fm)
        assertEquals((100_000L until 100_020L).toList(), queue.playAsHost(20) { false })
        assertTrue(seeds.isEmpty())
    }

    @Test fun switchingTheSettingAppliesToTheNextSongs() = runBlocking {
        val queue = NeteaseRadioQueue(batches(1L..30L), ::fm)
        val played = queue.playAsHost(20) { it < 10 }
        assertEquals((1L..10L).toList(), played.take(10))
        assertTrue(played.drop(10).all { it >= 100_000L })
    }

    @Test fun brokenOrEmptyHeartModeFallsBackToFm() = runBlocking {
        val broken = NeteaseRadioQueue({ seeds += it; throw NeteaseApiException("接口异常", 500) }, ::fm)
        assertEquals(20, broken.playAsHost(20).size)
        assertEquals("连续失败两次后不再请求", 2, seeds.size)
        assertEquals(20, NeteaseRadioQueue({ emptyList() }, ::fm).playAsHost(20).size)
    }

    @Test fun offlineDoesNotDropHeartModeAndExpiredLoginIsReported() = runBlocking {
        var online = false
        val queue = NeteaseRadioQueue({ if (online) (1L..30L).map(::song) else throw IOException("断网") },
            { if (online) fm() else throw IOException("断网") })
        repeat(3) { assertTrue(runCatching { queue.window(0, true) }.exceptionOrNull() is IOException) }
        online = true
        assertEquals((1L..6L).toList(), ids(queue.window(0, true)))
        val expired = NeteaseRadioQueue({ throw NeteaseApiException("请先登录", 301) }, ::fm)
        assertEquals(301, (runCatching { expired.window(0, true) }.exceptionOrNull() as NeteaseApiException).apiCode)
    }

    @Test fun heartResponseKeepsSongDetailsAndSkipsUnavailableSongs() = runBlocking {
        val tracks = JSONObject("""{"data":[{"id":1,"recommended":true,"alg":"a","songInfo":{"id":1,"name":"晴天","dt":269000,
            "ar":[{"id":6452,"name":"周杰伦"}],"al":{"id":18896,"name":"叶惠美","picUrl":"http://p1.music.126.net/a.jpg"},
            "privilege":{"st":0,"pl":320000,"fl":320000,"fee":0}}},{"id":2},
            {"id":3,"songInfo":{"id":3,"name":"下架","privilege":{"st":-200,"pl":0,"fl":0,"fee":0}}}]}""").parseHeartTracks()
        assertEquals(listOf("晴天", "下架"), tracks.map { it.track.title })
        assertEquals("周杰伦" to 269000L, tracks[0].track.artists to tracks[0].track.durationMs)
        var first = true
        val queue = NeteaseRadioQueue({ if (first) tracks.also { first = false } else emptyList() }, ::fm)
        assertEquals(listOf(1L, 100_000L), ids(queue.window(0, true)).take(2))
    }
}

package com.musicone.source.kugou

import com.musicone.source.sdk.SourcePlaybackPurpose
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class KugouPlaybackReuseTest {
    private var now = 1_000_000L
    private val reuse = KugouPlaybackReuse { now }
    private fun source(url: String) = PlaybackSource(url, AudioQuality.LOSSLESS, AudioQuality.LOSSLESS, 999_000, "flac", false,
        fetchedAtMs = now)

    @Test fun concurrentRequestsForTheSameTrackShareOneLoad() {
        val loads = AtomicInteger()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(3)
        try {
            val results = List(3) {
                pool.submit<PlaybackSource> {
                    reuse.obtain("a|song|LOSSLESS", inspectMedia = true, reuse = true) {
                        loads.incrementAndGet(); entered.countDown()
                        check(release.await(5, TimeUnit.SECONDS)); source("u1")
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            release.countDown()
            assertEquals(listOf("u1", "u1", "u1"), results.map { it.get(5, TimeUnit.SECONDS).url })
            assertEquals(1, loads.get())
        } finally { pool.shutdownNow() }
    }

    @Test fun inspectedResultServesBothKindsButUninspectedDoesNotSatisfyPlayback() {
        var loads = 0
        reuse.obtain("k", inspectMedia = false, reuse = true) { loads++; source("plain") }
        assertEquals("plain", reuse.obtain("k", inspectMedia = false, reuse = true) { loads++; source("x") }.url)
        assertEquals("checked", reuse.obtain("k", inspectMedia = true, reuse = true) { loads++; source("checked") }.url)
        assertEquals("checked", reuse.obtain("k", inspectMedia = false, reuse = true) { loads++; source("y") }.url)
        assertEquals(2, loads)
    }

    @Test fun expiredOrBypassedResultsAreFetchedAgainAndFailuresAreNotCached() {
        reuse.obtain("k", true, true) { source("old") }
        now += KugouPlaybackReuse.REUSE_WINDOW_MS
        assertEquals("new", reuse.obtain("k", true, true) { source("new") }.url)
        // 播放出错恢复时绕过复用，并用新结果替换
        assertEquals("fresh", reuse.obtain("k", true, reuse = false) { source("fresh") }.url)
        assertEquals("fresh", reuse.obtain("k", true, true) { source("unused") }.url)
        assertThrows(IllegalStateException::class.java) { reuse.obtain("bad", true, true) { error("换票失败") } }
        assertEquals("ok", reuse.obtain("bad", true, true) { source("ok") }.url)
        reuse.clear()
        assertEquals("after-clear", reuse.obtain("k", true, true) { source("after-clear") }.url)
    }

    @Test fun prefetchProbesSingleTierWhilePlaybackKeepsFallbackLadder() {
        assertEquals(
            listOf(AudioQuality.HI_RES),
            kugouResolveQualityCandidates(AudioQuality.HI_RES, automatic = true, purpose = SourcePlaybackPurpose.PREFETCH),
        )
        assertEquals(
            listOf(AudioQuality.LOSSLESS),
            kugouResolveQualityCandidates(AudioQuality.LOSSLESS, automatic = true, purpose = SourcePlaybackPurpose.PREFETCH),
        )
        assertEquals(
            listOf(AudioQuality.HI_RES, AudioQuality.LOSSLESS, AudioQuality.EXHIGH, AudioQuality.STANDARD),
            kugouResolveQualityCandidates(AudioQuality.HI_RES, automatic = true, purpose = SourcePlaybackPurpose.PLAYBACK),
        )
        assertEquals(
            listOf(AudioQuality.LOSSLESS),
            kugouResolveQualityCandidates(AudioQuality.LOSSLESS, automatic = false, purpose = SourcePlaybackPurpose.PLAYBACK),
        )
    }

    @Test fun kugouLyricsSearchFillsFallbackDfidInsteadOfDash() {
        val capturedUrls = mutableListOf<String>()
        val client = KugouLyricsClient(get = { url, _, _ ->
            capturedUrls += url
            """{"status":200,"candidates":[]}"""
        }, clock = { 1_700_000_000_000L })
        val track = MusicTrack("kugou-HASH", title = "歌名", artists = "歌手",
            qualityIds = mapOf(AudioQuality.STANDARD to "HASH"))
        client.lyrics(track, "userid=7; token=t; KUGOU_API_MID=mid123")
        assertTrue(capturedUrls.first().contains("/v1/search?"))
        assertTrue(capturedUrls.first().contains("dfid=${KugouProtocol.fallbackDfidForMid("mid123")}"))
    }
}

package com.musicone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LyricEntranceRepairTest {
    private val song = LyricPresentation("a", MusicSource.QQ, 180_000L, emptyList())

    private fun repair(window: LyricWindow, entering: Boolean) = runBlocking {
        repairLyricWindowAfterResume(song, window, false, emptyList(), LyricWindowMotion(), LyricHeldTrackTransition(),
            this, null, 100f, PlaybackProgressSnapshot("a", 0L, 1L), null, entering) { fail("同一首不应重建窗口") }
    }

    @Test fun openingPageDoesNotForceFallbackWhileLyricsAreEntering() {
        val window = LyricWindow(song)
        repair(window, entering = true)
        assertFalse(window.displayFallback)
        repair(window, entering = false)
        assertTrue(window.displayFallback)
    }

    @Test fun enteringPanelIsNotHeldByItsOwnClip() {
        assertFalse(lyricWindowNeedsLayoutProof(entering = true, preparing = true, fallback = false, ready = false))
        assertFalse(lyricWindowNeedsLayoutProof(entering = true, preparing = false, fallback = true, ready = false))
        assertTrue(lyricWindowNeedsLayoutProof(entering = false, preparing = true, fallback = false, ready = false))
        assertTrue(lyricWindowNeedsLayoutProof(entering = false, preparing = false, fallback = true, ready = false))
        assertFalse(lyricWindowNeedsLayoutProof(entering = false, preparing = false, fallback = true, ready = true))
    }
}

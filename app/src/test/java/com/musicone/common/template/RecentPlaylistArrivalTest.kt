package com.musicone

import org.junit.Assert.*
import org.junit.Test

class RecentPlaylistArrivalTest {
    private val old = listOf("songs", "a", "b")
    private fun change(new: List<String>, visible: Boolean = true, from: List<String> = old) = recentPlaylistChange(from, new, 1, visible)

    @Test fun newPlaylistArrivesOnlyWhenItsSlotIsVisible() {
        assertEquals(RecentPlaylistChange.ARRIVE, change(listOf("songs", "c", "a", "b")))
        assertEquals(RecentPlaylistChange.SHIFT, change(listOf("songs", "c", "a", "b"), visible = false))
        assertEquals(RecentPlaylistChange.ARRIVE, change(listOf("songs", "a"), from = listOf("songs")))
    }

    @Test fun replayedPlaylistMovesInsteadOfArriving() =
        assertEquals(RecentPlaylistChange.SHIFT, change(listOf("songs", "b", "a")))

    @Test fun firstLoadAccountSwitchAndUnchangedHeadAreDirect() {
        assertEquals(RecentPlaylistChange.DIRECT, change(listOf("songs", "a"), from = emptyList()))
        assertEquals(RecentPlaylistChange.DIRECT, change(listOf("songs", "x", "y")))
        assertEquals(RecentPlaylistChange.DIRECT, change(listOf("songs", "a")))
    }

    @Test fun partlyClippedSlotCountsAsVisible() {
        assertTrue(recentSlotVisible(-99, 100, 0, 500))
        assertTrue(recentSlotVisible(499, 100, 0, 500))
        assertFalse(recentSlotVisible(-100, 100, 0, 500))
        assertFalse(recentSlotVisible(500, 100, 0, 500))
    }
}

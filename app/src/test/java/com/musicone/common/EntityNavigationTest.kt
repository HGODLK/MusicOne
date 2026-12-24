package com.musicone

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EntityNavigationTest {
    @Test fun searchAvatarKeepsItsPlaceholderAndFadeAcrossHandoff() = runBlocking {
        val nav = EntityNavigation(CoroutineScope(coroutineContext + BroadcastFrameClock()))
        val avatar = ArtistAvatarPresentation(null, search = true)
        val singer = MainSourceArtist("mid", "歌手", null, MusicSource.NETEASE)
        nav.open(EntityTarget.Artist(singer), sourceKey = "search:ALL:mid", sourceAvatar = avatar)
        val shared = requireNotNull(nav.pages.single().artistAvatar)
        assertSame(avatar, shared)
        assertEquals(1f, shared.placeholderAlpha.value, 0f)
        shared.supplyDetailUrl("https://example.org/detail.jpg")
        assertEquals("https://example.org/detail.jpg", avatar.url)
        assertSame(avatar.imageAlpha, shared.imageAlpha)
        coroutineContext.cancelChildren()
    }

    @Test fun artistWaitsForShownAndFinishesEntranceAcrossCancelledBack() = runBlocking {
        val clock = BroadcastFrameClock()
        val phase = mutableStateOf(MotionPhase.MOVING)
        val activation = PlaylistContentActivation(false)
        val job = launch(clock, start = CoroutineStart.UNDISPATCHED) { activation.activateAfterShown { phase.value } }
        var time = 0L
        suspend fun frame() {
            Snapshot.sendApplyNotifications()
            yield()
            time += 16_666_667L
            clock.sendFrame(time)
            yield()
        }
        try {
            repeat(30) { frame() }
            assertFalse(activation.mounted)
            phase.value = MotionPhase.SHOWN
            assertFalse(activation.mounted)
            repeat(5) { frame() }
            assertTrue(activation.mounted)
            phase.value = MotionPhase.DRAGGING
            repeat(3) { frame() }
            phase.value = MotionPhase.SHOWN
            repeat(30) { frame() }
            assertTrue(job.isCompleted)
            assertEquals(1f, activation.entrance.value, 0f)
        } finally { job.cancelAndJoin() }
    }

    @Test fun ninthPageDropsOldestAndReturnsThroughRemainingEight() = runBlocking {
        val clock = BroadcastFrameClock()
        val nav = EntityNavigation(CoroutineScope(coroutineContext + clock))
        var time = 0L
        suspend fun settle() { repeat(65) { yield(); time += 16_666_667; clock.sendFrame(time); yield() } }
        repeat(9) { index ->
            nav.open(EntityTarget.Artist(MainSourceArtist("mid$index", "歌手$index", null, MusicSource.QQ)))
            settle()
        }
        assertEquals(8, nav.pages.size)
        assertEquals("mid1", (nav.pages.first().target as EntityTarget.Artist).singer.id)
        assertNull(nav.pages.first().sourceMenu)
        assertEquals(Rect.Zero, nav.pages.first().origin)
        repeat(8) { nav.back(); settle() }
        assertTrue(nav.pages.isEmpty())
        assertFalse(nav.moving)
        coroutineContext.cancelChildren()
    }
    @Test fun duplicateTapWhileMovingDoesNotPushTwice() = runBlocking {
        val clock = BroadcastFrameClock()
        val nav = EntityNavigation(CoroutineScope(coroutineContext + clock))
        val target = EntityTarget.Artist(MainSourceArtist("mid", "歌手", null, MusicSource.QQ))
        nav.open(target); nav.open(target)
        assertEquals(1, nav.pages.size)
        coroutineContext.cancelChildren()
    }
    @Test fun backDuringOpeningContinuesFromCurrentPosition() = runBlocking {
        val clock = BroadcastFrameClock()
        val nav = EntityNavigation(CoroutineScope(coroutineContext + clock))
        nav.open(EntityTarget.Artist(MainSourceArtist("mid", "歌手", null, MusicSource.QQ)))
        var time = 0L
        repeat(8) { yield(); time += 16_666_667; clock.sendFrame(time); yield() }
        val frame = nav.pages.single()
        val before = frame.progress.value
        assertTrue(before > 0f && before < 1f)
        nav.back()
        assertEquals(before, frame.progress.value)
        repeat(40) { yield(); time += 16_666_667; clock.sendFrame(time); yield() }
        assertTrue(nav.pages.isEmpty())
        assertFalse(nav.moving)
        coroutineContext.cancelChildren()
    }
}

package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MscsTrackStartTest {
    private fun spec(fields: String) = parseMscsMotions(JSONObject(
        """{"animate":[{"when":"playing","property":"rotate","from":0,"to":360,"duration":36000$fields}]}"""), emptyMap()).single()

    @Test fun hostStaggersSpinningByDefault() {
        assertEquals(MSCS_DEFAULT_TRACK_START, spec(""","loop":true""").trackStart)
        fun start(trigger: String, property: MscsProperty = MscsProperty.ROTATE, alternate: Boolean = false) =
            mscsTrackStart(trigger, property, true, alternate, null, null)
        assertEquals(MSCS_DEFAULT_TRACK_START, start("playing+!lyrics"))
        // 摆动、缩放、与播放无关的旋转照旧不停。
        assertNull(start("playing", alternate = true))
        assertNull(start("playing", MscsProperty.SCALE))
        assertNull(start("always"))
        assertNull(start("!playing"))
    }

    @Test fun authorsFieldsWinAndOnlyApplyToLoops() {
        assertNull(spec(""","loop":true,"trackDelay":0""").trackStart)
        assertNull(spec(""","trackDelay":150""").trackStart)
        assertEquals(MscsTrackStart(150, 0), spec(""","loop":true,"trackDelay":150""").trackStart)
        assertEquals(MscsTrackStart(150, 300), spec(""","loop":true,"trackDelay":150,"trackRamp":300""").trackStart)
    }

    @Test fun rampStartsStillAndEndsAtFullSpeed() {
        assertEquals(0f, mscsRampSpeed(0.0, 300), 0f)
        assertEquals(.5f, mscsRampSpeed(150.0, 300), .001f)
        assertEquals(1f, mscsRampSpeed(900.0, 300), 0f)
        assertEquals(1f, mscsRampSpeed(0.0, 0), 0f)
    }

    @Test fun waitsForNewTrackButResumesAtOnceAfterPause() = runTest {
        val motion = spec(""","loop":true,"trackDelay":150,"trackRamp":300""")
        val track = MscsMotionTrack(motion)
        var state by mutableStateOf(MscsTrackMotionState(holds = true, visible = true, reset = false, track = "a"))
        var heard by mutableStateOf<String?>("a")
        val clock = BroadcastFrameClock()
        val job = launch(clock) { followMscsTracks(track, motion.trackStart!!, { state }) { heard == it } }
        var frame = 0L
        suspend fun frames(count: Int) = repeat(count) {
            Snapshot.sendApplyNotifications()
            runCurrent()
            frame += 16_000_000L
            clock.sendFrame(frame)
            advanceTimeBy(16)
            runCurrent()
        }
        frames(20)
        val before = track.value
        assertTrue(before > 1f)

        // 暂停再播放：不等待，马上接着转。
        state = state.copy(holds = false); frames(5)
        val paused = track.value
        frames(5)
        assertEquals(paused, track.value, 0f)
        state = state.copy(holds = true); frames(5)
        assertTrue(track.value > paused + .4f)

        // 换歌：封面归零后一直停着，出声以前不动。
        heard = null
        state = state.copy(track = "b")
        track.rewind()
        frames(40)
        assertEquals(0f, track.value, 0f)
        heard = "b"
        frames(8)
        assertEquals(0f, track.value, 0f)
        frames(40)
        assertTrue(track.value > 1f)

        // 收起时换的歌，展开后照常转。
        state = state.copy(visible = false); frames(2)
        state = state.copy(track = "c"); frames(2)
        val hidden = track.value
        state = state.copy(visible = true); frames(6)
        assertTrue(track.value > hidden + .4f)
        job.cancel()
    }
}

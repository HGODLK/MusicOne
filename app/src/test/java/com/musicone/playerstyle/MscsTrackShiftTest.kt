package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import com.musicone.TrackTransitionDirection
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 切歌过渡进度：绑定校验、起点方向、封面优先与默认节奏。 */
class MscsTrackShiftTest {
    @Test fun anyElementCanBindShiftInBasicLayouts() {
        val manifest = JSONObject("""{"format":"musicone-player","schemaVersion":1,"id":"t","name":"t",
            "layouts":{"phonePortrait":{"elements":[
              {"id":"a","type":"artwork","x":0.5,"y":0.5,"widthDp":100,"heightDp":100,
               "style":{"transition":"slide","neighborsAtRest":false}},
              {"id":"t","type":"title","x":0.5,"y":0.8,"width":0.8,"heightDp":30,
               "bind":{"x":{"from":"@track.shift","range":[0,200]}}}]}}}""")
        validateMscs(MscsPackage(manifest, emptyMap()))
        val layout = manifest.getJSONObject("layouts").getJSONObject("phonePortrait")
        assertEquals(setOf(MSCS_TRACK_SHIFT), mscsBoundSignals(layout))
        val cover = parseMscsLayout(layout, emptyMap(), setOf("playing")).elements.first { it.id == "a" }.extras!!.cover!!
        assertFalse(cover.atRest)
    }

    @Test fun startFollowsDirectionAndContinuesFromCurrentPlace() {
        assertEquals(1f, mscsTrackShiftStart(0f, TrackTransitionDirection.NEXT), 0f)
        assertEquals(-1f, mscsTrackShiftStart(0f, TrackTransitionDirection.PREVIOUS), 0f)
        assertEquals(1.4f, mscsTrackShiftStart(.4f, TrackTransitionDirection.NEXT), .001f)
        assertEquals(-.6f, mscsTrackShiftStart(.4f, TrackTransitionDirection.PREVIOUS), .001f)
        assertEquals(2f, mscsTrackShiftStart(1.8f, TrackTransitionDirection.NEXT), 0f)
    }

    @Test fun coverOwnsTheValueWhileAttached() {
        val shift = MscsTrackShift()
        assertEquals(0f, shift.value, 0f)
        val source = { .3f }
        shift.attach(source)
        assertTrue(shift.driven)
        assertEquals(.3f, shift.value, 0f)
        shift.detach(source)
        assertFalse(shift.driven)
        assertEquals(0f, shift.value, 0f)
    }

    @Test fun defaultRhythmEndsAtRest() = runBlocking {
        val clock = BroadcastFrameClock()
        val shift = MscsTrackShift()
        val job = launch(clock) { shift.run(TrackTransitionDirection.PREVIOUS) }
        yield()
        assertEquals(-1f, shift.value, 0f)
        assertTrue(shift.moving)
        var time = 0L
        repeat(400) {
            if (job.isActive) { clock.sendFrame(time); time += 16_000_000L; yield() }
        }
        assertTrue(job.isCompleted)
        assertEquals(0f, shift.value, 0f)
        assertFalse(shift.moving)
    }
}

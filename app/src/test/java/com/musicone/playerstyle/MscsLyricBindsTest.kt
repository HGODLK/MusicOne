package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import com.musicone.LyricLineProperty
import com.musicone.LyricWordBindings
import com.musicone.LyricWordProperty
import com.musicone.PlayerOverscrollState
import com.musicone.PlayerOverscrollStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 逐字、逐行绑定与可调超拉：作者写多少生效多少，不写与原来一致。 */
class MscsLyricBindsTest {
    private fun accepts(type: String, body: String) = JSONObject("""{"format":"musicone-player","schemaVersion":1,
        "id":"t","name":"t","version":"1","layouts":{"phonePortrait":{"elements":[
        {"id":"v","type":"$type","x":0.5,"y":0.5,"widthDp":200,"heightDp":24,$body}]}}}""")
        .also { validateMscs(MscsPackage(it, emptyMap())) }.let {
            parseMscsLayout(it.getJSONObject("layouts").getJSONObject("phonePortrait"), emptyMap(), setOf("playing")).elements.single() }

    private fun rejects(type: String, body: String) {
        assertThrows(body, IllegalArgumentException::class.java) { accepts(type, body) }
    }

    @Test fun lineBindFollowsTheAuthorsCurve() {
        val style = accepts("lyrics", """"lineBind":{
            "delay":{"from":"@line.offset","in":[0,5],"range":[0,200]},
            "stiffness":{"from":"@line.distance","in":[0,3],"range":[240,90]}}""").extras!!.lineMotion!!
        assertEquals(setOf(LyricLineProperty.DELAY, LyricLineProperty.STIFFNESS), style.binds.map { it.property }.toSet())
        assertEquals(0L, style.delayNanos(-3))
        assertEquals(80_000_000L, style.delayNanos(2))
        assertEquals(90f, style.stiffness(-3), .001f)
        assertEquals(240f, style.stiffness(0), .001f)
    }

    @Test fun nothingWrittenMeansNothingChanges() {
        val extras = accepts("lyrics", """"style":{"fontSize":22}""")
        assertNull(extras.extras!!.lineMotion)
        assertEquals(LyricWordBindings.None, extras.extras!!.wordBinds)
        assertNull(extras.style.lyrics!!.words.softEdgeDp)
        assertNull(accepts("progress", """"style":{"thickness":4}""").style.overscroll)
        assertNull(accepts("progress", """"style":{"overscroll":false}""").style.overscroll)
    }

    @Test fun wordBindReadsPivotSplitFactorsAndEdge() {
        val element = accepts("lyrics", """"style":{"wordSoftEdge":0,"glowColor":"#FF0000"},
            "wordBind":{"pivot":[0.5,1],"split":"char","overlap":1.5,"y":{"from":"@word.active","range":[0,-4]},
              "glow":[{"from":"@word.active","range":[0,10]},{"from":"@word.duration","in":[300,900],"range":[0,1]}]}""")
        val words = element.extras!!.wordBinds
        assertEquals(1f, words.pivotY!!, 0f)
        assertTrue(words.splitChars)
        assertEquals(1.5f, words.overlap, 0f)
        assertEquals(3, words.binds.size)
        assertEquals(2, words.binds.count { it.property == LyricWordProperty.GLOW })
        assertEquals(10f, words.glowPeakDp, 0f)
        assertEquals(0f, element.style.lyrics!!.words.softEdgeDp!!, 0f)
        assertFalse(element.style.lyrics!!.words.glowColor == null)
    }

    @Test fun malformedBindsAreRejected() {
        rejects("lyrics", """"lineBind":{"delay":{"from":"@line.offset","range":[0,200]}}""")
        rejects("lyrics", """"lineBind":{"delay":{"from":"@line.offset","in":[5,0],"range":[0,200]}}""")
        rejects("lyrics", """"lineBind":{"delay":{"from":"@progress","in":[0,5],"range":[0,200]}}""")
        rejects("lyrics", """"lineBind":{"damping":{"from":"@line.offset","in":[0,5],"range":[0,1]}}""")
        rejects("lyrics", """"lineBind":{"wave":{"from":"@line.offset","in":[0,5],"range":[0,1]}}""")
        rejects("lyrics", """"wordBind":{"split":"letter"}""")
        rejects("lyrics", """"wordBind":{"overlap":4}""")
        rejects("lyrics", """"wordBind":{"overlap":"1"}""")
        rejects("lyrics", """"wordBind":{"pivot":[0.5]}""")
        rejects("lyrics", """"wordBind":{"glow":{"from":"@word.duration","range":[0,1]}}""")
        rejects("lyrics", """"wordBind":{"y":[]}""")
        rejects("progress", """"style":{"overscroll":{"stretch":"far"}}""")
    }

    @Test fun overscrollObjectTunesEachValueAndWorksForVolume() {
        for (type in listOf("progress", "volume")) assertEquals(PlayerOverscrollStyle(stretch = .1f, damping = .5f),
            accepts(type, """"style":{"overscroll":{"stretch":0.1,"damping":0.5}}""").style.overscroll)
    }

    @Test fun bouncyReleaseCompressesTowardTheSameAnchor() = runBlocking {
        val clock = BroadcastFrameClock()
        val state = PlayerOverscrollState(CoroutineScope(coroutineContext + clock))
        state.pull(-.5f, PlayerOverscrollStyle(stretch = .2f, damping = .3f))
        assertEquals(1.12f, state.scale, .001f)
        state.release()
        var lowest = 2f
        repeat(400) {
            yield()
            clock.sendFrame(it * 16_666_667L)
            lowest = minOf(lowest, state.scale)
            assertEquals(-1f, state.direction, 0f)
        }
        assertTrue(lowest < .99f)
        assertEquals(1f, state.scale, 0f)
    }
}

package com.musicone.playerstyle

import androidx.compose.animation.core.SpringSpec
import androidx.compose.runtime.MonotonicFrameClock
import com.musicone.PHONE_PLAYER_TURN_STIFFNESS
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 作者可调的弹簧：状态切换与松手收尾，进入和离开分别取值，不写时与原来一致。 */
class MscsSpringTest {
    private fun layout(change: String = "", drag: String = "") = JSONObject("""{"format":"musicone-player","schemaVersion":1,"id":"s","name":"s",
        "states":[{"key":"open"}],"layouts":{"phonePortrait":{"elements":[{"id":"a","type":"shape","widthDp":10,"heightDp":10,
        "states":{"open":{"dy":40$change}}$drag}]}}}""").also { validateMscs(MscsPackage(it, emptyMap())) }
        .getJSONObject("layouts").getJSONObject("phonePortrait")

    private fun nodes(layout: JSONObject, active: Set<String>) = mscsRenderElements(parseMscsLayout(layout, emptyMap(), active).elements,
        emptyMap(), active).map { MscsStageNode(it.spec.id, it) }

    private fun timing(layout: JSONObject, from: Set<String>, to: Set<String>) =
        mscsStageTimings(nodes(layout, from), nodes(layout, to))["a"]

    private fun drag(extra: String = "") = requireNotNull(parseMscsDrag(layout(drag = ""","drag":{"state":"open","direction":"up",
        "distance":100$extra}""").getJSONArray("elements").getJSONObject(0)))

    @Test fun enteringAndLeavingPickTheirOwnSpring() {
        val open = setOf("open")
        val both = layout(""","stiffness":500,"damping":0.6,"leave":{"stiffness":120}""")
        assertEquals(MscsSpring(500f, .6f), timing(both, emptySet(), open)?.spring)
        assertEquals(MscsSpring(120f, null), timing(both, open, emptySet())?.spring)
        val one = layout(""","damping":0.5""")
        assertEquals(timing(one, emptySet(), open), timing(one, open, emptySet()))
        assertEquals(100, timing(layout(""","duration":300,"leave":{"duration":100,"curve":"linear"}"""), open, emptySet())?.durationMs)
        assertNull(timing(layout(), emptySet(), open))
    }

    @Test fun springValuesReachTheAnimation() {
        fun spec(timing: MscsTiming?) = mscsTransition<Float>(timing) as SpringSpec
        val own = spec(MscsTiming(320, 0, MscsCurve.SPRING, MscsSpring(700f, .4f)))
        assertEquals(700f, own.stiffness, 0f)
        assertEquals(.4f, own.dampingRatio, 0f)
        assertEquals(PHONE_PLAYER_TURN_STIFFNESS, spec(MscsTiming(320, 0, MscsCurve.SPRING, MscsSpring(null, .4f))).stiffness, 0f)
        assertEquals(1f, spec(null).dampingRatio, 0f)
        assertEquals(PHONE_PLAYER_TURN_STIFFNESS, spec(null).stiffness, 0f)
    }

    @Test fun dragReadsBothDirections() {
        val spec = drag(""","stiffness":400,"damping":0.5,"leave":{"stiffness":90,"damping":1}""")
        assertEquals(MscsSpring(400f, .5f), spec.opening)
        assertEquals(MscsSpring(90f, 1f), spec.closing)
        assertEquals(MscsSpring(400f, null), drag(""","stiffness":400""").closing)
        assertNull(drag().opening)
        assertNull(drag().closing)
    }

    /** 松手收尾逐帧的进度；每帧走 8 毫秒。 */
    private fun settle(spec: MscsDragSpec, open: Boolean = true, velocity: Float = 0f): List<Float> = runBlocking {
        val travel = MscsTravel(spec, false, 100f, 1f).also { it.move(60f) }
        val seen = arrayListOf(travel.motion)
        val clock = object : MonotonicFrameClock {
            private var now = System.nanoTime()
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                now += 8_000_000L
                kotlinx.coroutines.yield()
                return onFrame(now).also { seen += travel.motion }
            }
        }
        travel.settle(open, velocity)
        withContext(clock) { travel.run(requireNotNull(travel.release)) }
        seen + travel.motion
    }

    @Test fun releaseUsesTheAuthorsSpringAndStillLands() {
        val bouncy = settle(drag(""","stiffness":300,"damping":0.4"""))
        assertTrue("会弹的弹簧要看得见冲过头", bouncy.max() > 1.02f)
        assertEquals(1f, bouncy.last(), 0f)
        val plain = settle(drag())
        assertTrue(plain.all { it in 0f..1f })
        assertEquals(1f, plain.last(), 0f)
        assertTrue("硬度越大越快", settle(drag(""","stiffness":2000""")).size < settle(drag(""","stiffness":60""")).size)
        val closing = settle(drag(""","stiffness":300,"damping":1,"leave":{"damping":0.4}"""), open = false)
        assertTrue(closing.min() < -.005f)
        assertEquals(0f, closing.last(), 0f)
    }

    /** 冲过头的途中又按住：画面停在原处，往回拖连续。 */
    @Test fun catchingPastTheEndDoesNotJump() {
        val travel = MscsTravel(drag(""","damping":0.4"""), true, 100f, 1f, 1.08f, 1.08f)
        travel.move(0f)
        assertEquals(1.08f, travel.motion, .001f)
        assertEquals(1f, travel.progress, 0f)
        travel.move(-18f)
        assertEquals(.9f, travel.motion, .001f)
        travel.move(50f)
        assertEquals(1.08f, travel.motion, .001f)
    }

    @Test fun mistakesAreExplained() {
        fun reject(word: String, body: () -> Unit) {
            val message = assertThrows(IllegalArgumentException::class.java, body).message.orEmpty()
            assertTrue("“$message”里应当有 $word", word in message)
        }
        reject("duration") { layout(""","stiffness":200,"duration":300""") }
        reject("stiffness") { layout(""","stiffness":5""") }
        reject("leave") { layout(""","leave":{"opacity":0}""") }
        reject("settle") { drag(""","settle":"smooth","stiffness":200""") }
        reject("damping") { drag(""","damping":3""") }
    }
}

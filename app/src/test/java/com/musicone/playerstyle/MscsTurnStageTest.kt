package com.musicone.playerstyle

import androidx.compose.runtime.BroadcastFrameClock
import com.musicone.PhonePlayerTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsTurnStageTest {
    private fun scene(vararg elements: Pair<String, String>) = mscsRenderElements(parseMscsLayout(JSONObject()
        .put("elements", JSONArray().apply {
            elements.forEach { (id, type) -> put(JSONObject().put("id", id).put("type", type)) }
        }), emptyMap()).elements, emptyMap())

    private fun nodes(vararg elements: Pair<String, String>) = scene(*elements).let { list ->
        mscsElementKeys(list).mapIndexed { index, key -> MscsStageNode(key, list[index]) }
    }

    @Test fun sameIdWinsThenSameTypeContinues() {
        val before = nodes("t1" to "title", "t2" to "title", "menu" to "menu")
        assertEquals(listOf("t2", "t1", "queue"),
            mscsPairedKeys(before, scene("t2" to "title", "other" to "title", "queue" to "queue")))
        // 相同 id 但类型变了，不能接续；键也不能与仍在画面上的旧元素撞车。
        assertEquals(listOf("menu#1"), mscsPairedKeys(nodes("menu" to "menu"), scene("menu" to "queue")))
    }

    @Test fun departingElementOnlyReturnsToItself() {
        val place = MscsPlacement(0f, 0f, 1, 1, 10f, 20f, 0)
        val before = nodes("a" to "queue").map { it.copy(departure = place) }
        assertEquals(listOf("a"), mscsPairedKeys(before, scene("a" to "queue")))
        assertEquals(listOf("b"), mscsPairedKeys(before, scene("b" to "queue")))
    }

    @Test fun departedElementKeepsItsPhysicalPlace() {
        // 竖屏 100x200 里左上角的 10x10，转到横屏画布 200x100 后仍应落在同一物理位置。
        val place = MscsPlacement(0f, 0f, 10, 10, 100f, 200f, 0)
        val (left, top) = mscsDepartedOrigin(place, 90, 200f, 100f)
        assertEquals(0f, left, .01f)
        assertEquals(90f, top, .01f)
        val (sameLeft, sameTop) = mscsDepartedOrigin(place, 0, 100f, 200f)
        assertEquals(0f, sameLeft, .01f)
        assertEquals(0f, sameTop, .01f)
    }

    @Test fun oneSidedElementsFadeAndReverseFromCurrentOpacity() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        var time = 0L
        suspend fun frames(count: Int) = repeat(count) { yield(); time += 16_000_000L; clock.sendFrame(time); yield() }
        try {
            val stage = MscsTurnStage(scope, PhonePlayerTurn(scope))
            val portrait = scene("title" to "title", "menu" to "menu")
            val landscape = scene("title" to "title", "queue" to "queue")
            stage.sync(portrait, 0)
            assertNull(stage.alpha("menu"))
            stage.record("menu", MscsPlacement(0f, 0f, 10, 10, 100f, 200f, 0))
            stage.sync(landscape, 90)
            assertEquals(listOf("menu", "title", "queue"), stage.nodes.map { it.key })
            assertNull(stage.alpha("title"))
            frames(6)
            val menu = requireNotNull(stage.alpha("menu"))
            val queue = requireNotNull(stage.alpha("queue"))
            assertTrue(menu in .01f.rangeTo(.99f) && queue in .01f.rangeTo(.99f))
            stage.record("queue", MscsPlacement(0f, 0f, 10, 10, 200f, 100f, 90))
            stage.sync(portrait, 0)
            assertEquals(menu, requireNotNull(stage.alpha("menu")), .001f)
            assertEquals(queue, requireNotNull(stage.alpha("queue")), .001f)
            frames(120)
            assertEquals(listOf("title", "menu"), stage.nodes.map { it.key })
            assertNull(stage.alpha("menu"))
        } finally { coroutineContext.cancelChildren() }
    }

    @Test fun playKeyContinuesIntoControlsInsteadOfFading() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        try {
            val stage = MscsTurnStage(scope, PhonePlayerTurn(scope))
            stage.sync(scene("controls" to "controls", "play" to "playPause"), 0)
            stage.record("play", MscsPlacement(0f, 0f, 10, 10, 100f, 200f, 0))
            stage.sync(scene("controls" to "controls"), 90)
            assertEquals(listOf("controls"), stage.nodes.map { it.key })
        } finally { coroutineContext.cancelChildren() }
    }

    @Test fun tabletLayoutChangeSwapsWithoutLeftovers() = runBlocking {
        val stage = MscsTurnStage(this, null)
        stage.sync(scene("title" to "title", "menu" to "menu"), 0)
        stage.sync(scene("title" to "title"), 0)
        assertEquals(listOf("title"), stage.nodes.map { it.key })
    }

    @Test fun onlyDirectionalBackgroundsNeedANewLayer() {
        fun background(type: MscsBackgroundType) = MscsBackgroundSpec(type, androidx.compose.ui.graphics.Color.Black, null, "a")
        for (type in listOf(MscsBackgroundType.SOLID, MscsBackgroundType.FLOW))
            assertEquals(mscsBackgroundIdentity(background(type), 0), mscsBackgroundIdentity(background(type), 90))
        for (type in listOf(MscsBackgroundType.GRADIENT, MscsBackgroundType.IMAGE))
            assertTrue(mscsBackgroundIdentity(background(type), 0) != mscsBackgroundIdentity(background(type), 90))
    }
}

package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.runtime.BroadcastFrameClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 状态切换只改外观时保持画布节点与 generation；几何或排版变化仍走完整重排。 */
class MscsStageSwitchTest {
    private fun layout(vararg elements: JSONObject) = JSONObject()
        .put("elements", JSONArray().apply { elements.forEach(::put) })

    private fun element(id: String, type: String, body: String = "") = JSONObject(
        """{"id":"$id","type":"$type","x":0.5,"y":0.5,"widthDp":100,"heightDp":100${if (body.isEmpty()) "" else ",$body"}}""")

    private fun scene(layout: JSONObject, active: Set<String>) =
        mscsRenderElements(parseMscsLayout(layout, emptyMap(), active).elements, emptyMap(), active)

    private fun epoch(layout: JSONObject, active: Set<String>) = MscsStageEpoch(layout, active)

    @Test fun snapCoverKeepsFlightKeyAndSkipsMorphEvenOnPlaybackChange() = runBlocking {
        val layout = layout(element("cover", "artwork"), element("toggle", "playPause"))
        val base = scene(layout, setOf("playing"))
        val docked = base.reversed().map { if (it.spec.id == "cover") it.copy(spec = it.spec.copy(x = .785f)) else it }
        val stage = MscsTurnStage(this, null)
        val left = androidx.compose.ui.geometry.Rect(0f, 0f, 100f, 100f)
        val right = androidx.compose.ui.geometry.Rect(180f, 10f, 240f, 70f)
        repeat(32) { index ->
            val menu = index % 2 == 1
            val active = if (menu) setOf("paused") else setOf("playing")
            stage.sync(if (menu) docked else base, 0, MscsStageEpoch(layout, active, snapMenuArtwork = menu))
            assertEquals("cover", stage.nodes.single { it.element.shared == PlayerSharedElement.ARTWORK }.key)
            assertEquals("toggle", stage.nodes.single { it.element.shared == PlayerSharedElement.PLAY_PAUSE }.key)
            val target = if (menu) right else left
            assertEquals(target, stage.morph("cover").place(target, stage.generation) { error("不应发起封面形变") })
        }
    }

    @Test fun appearanceOnlySwitchKeepsNodesAndGeneration() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(
            element("cover", "artwork", """"style":{"swipe":true},"states":{"paused":{"scale":0.9}}"""),
            element("title", "title", """"style":{"fontSize":18}"""),
        )
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val nodes = stage.nodes
        val generation = stage.generation
        val cover = nodes.first { it.key == "cover" }
        val title = nodes.first { it.key == "title" }

        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))

        assertEquals(generation, stage.generation)
        assertSame(nodes, stage.nodes)
        assertSame(cover, stage.nodes.first { it.key == "cover" })
        assertSame(title, stage.nodes.first { it.key == "title" })
        assertEquals(0.9f, cover.current.spec.extras!!.scaleX, 0.001f)
        // 没变化的元素连外观状态都没被改写。
        assertSame(title.element, title.current)
    }

    @Test fun hiddenPageSwitchesWithoutLeavingAnimationsBehind() = runBlocking(BroadcastFrameClock()) {
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        val layout = layout(element("cover", "artwork"),
            element("note", "text", """"text":"a","visibleWhen":"@playing""""),
            element("pause", "text", """"text":"b","visibleWhen":"@paused""""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val cover = stage.nodes.first { it.key == "cover" }.key
        stage.record("note", MscsPlacement(0f, 0f, 10, 10, 100f, 100f, 0))
        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")), instant = true)
        assertTrue(stage.nodes.none { it.departure != null })
        assertEquals(listOf(cover, "pause"), stage.nodes.map { it.key })
        assertTrue(stage.nodes.none { stage.fading(it.key) })
        scope.coroutineContext.cancelChildren()
    }

    @Test fun equalNodeListStillRefreshesLiveAppearance() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("cover", "artwork", """"style":{"swipe":true},"states":{"paused":{"scale":0.9}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))
        // 不算状态切换的更新又回到与最初相等的元素，外观不能停在暂停时。
        stage.sync(scene(layout, setOf("playing")), 0, null)
        assertEquals(1f, stage.nodes.single().current.spec.extras!!.scaleX, 0.001f)
    }

    @Test fun otherAppearanceOnlyStateGetsSameFastPath() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("shape", "shape", """"states":{"favorite":{"opacity":0.4}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val nodes = stage.nodes
        val generation = stage.generation

        stage.sync(scene(layout, setOf("playing", "favorite")), 0, epoch(layout, setOf("playing", "favorite")))

        assertEquals(generation, stage.generation)
        assertSame(nodes, stage.nodes)
        assertEquals(0.4f, stage.nodes.single().current.spec.opacity, 0.001f)
    }

    @Test fun geometryChangeStillRebuildsAndAnimates() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("cover", "artwork",
            """"style":{"swipe":true},"states":{"paused":{"x":0.4}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val nodes = stage.nodes
        val cover = nodes.single()
        val generation = stage.generation

        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))

        assertEquals(generation + 1, stage.generation)
        assertNotSame(nodes, stage.nodes)
        assertNotSame(cover, stage.nodes.single())
        assertEquals(0.4f, stage.nodes.single().element.spec.x, 0.001f)
    }

    @Test fun mixedSwitchOnlyReplacesGeometryChangedNode() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(
            element("cover", "artwork", """"style":{"swipe":true},"states":{"paused":{"x":0.4}}"""),
            element("title", "title", """"states":{"paused":{"scale":0.8}}"""),
        )
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val nodes = stage.nodes
        val cover = nodes.first { it.key == "cover" }
        val title = nodes.first { it.key == "title" }
        val generation = stage.generation

        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))

        assertEquals(generation + 1, stage.generation)
        assertNotSame(cover, stage.nodes.first { it.key == "cover" })
        assertSame(title, stage.nodes.first { it.key == "title" })
        assertEquals(0.8f, title.current.spec.extras!!.scaleX, 0.001f)
        assertEquals(0.4f, stage.nodes.first { it.key == "cover" }.element.spec.x, 0.001f)
    }

    @Test fun textMetricChangeFallsBackToFullLayout() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("title", "title",
            """"states":{"paused":{"style":{"fontSize":28}}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        val generation = stage.generation
        assertFalse(mscsAppearanceOnlyChange(
            scene(layout, setOf("playing")).single().spec,
            scene(layout, setOf("paused")).single().spec,
        ))

        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))

        assertEquals(generation + 1, stage.generation)
        assertEquals(28f, stage.nodes.single().element.spec.style.fontSize!!, 0.001f)
    }

    @Test fun membershipChangeFallsBackToSwitchWithDeparture() = runBlocking {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(coroutineContext + clock)
        try {
            val layout = layout(
                element("title", "title"),
                element("shape", "shape", """"visibleWhen":"@paused""""),
            )
            val stage = MscsTurnStage(scope, null)
            stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
            val generation = stage.generation
            assertEquals(listOf("title"), stage.nodes.map { it.key })

            stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))

            assertEquals(generation + 1, stage.generation)
            assertEquals(listOf("title", "shape"), stage.nodes.map { it.key })
        } finally { coroutineContext.cancelChildren() }
    }

    @Test fun reversalUsesLatestAppearanceActiveStatesForTiming() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("cover", "artwork",
            """"style":{"swipe":true},"states":{"paused":{"scale":0.9,"duration":400}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))
        assertEquals(400, stage.timing("cover")?.durationMs)

        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))

        assertEquals(400, stage.timing("cover")?.durationMs)
        assertEquals(1f, stage.nodes.single().current.spec.extras!!.scaleX, 0.001f)
    }

    @Test fun sharedElementSurvivesAppearanceSwitch() = runBlocking {
        val scope = CoroutineScope(coroutineContext)
        val layout = layout(element("cover", "artwork", """"style":{"swipe":true},"states":{"paused":{"scale":0.9}}"""))
        val stage = MscsTurnStage(scope, null)
        stage.sync(scene(layout, setOf("playing")), 0, epoch(layout, setOf("playing")))
        assertEquals(PlayerSharedElement.ARTWORK, stage.nodes.single().element.shared)
        stage.sync(scene(layout, setOf("paused")), 0, epoch(layout, setOf("paused")))
        assertNotNull(stage.nodes.single().current.shared)
        assertSame(PlayerSharedElement.ARTWORK, stage.nodes.single().current.shared)
    }
}
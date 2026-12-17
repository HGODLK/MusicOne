package com.musicone.playerstyle

import com.musicone.playerpage.PlayerSharedElement
import org.junit.Assert.*
import org.junit.Test

class PlayerChoicesTest {
    @Test fun classicUsesOnlyVisibleBarTargets() {
        val preset = PreparedPreset(classicPreset()) { pack ->
            MscsRuntime(MscsAssets(pack.assets, java.io.File(""), java.io.File("")), MscsPageState(emptyList(), null, { null }, {}), emptySet())
        }
        for (form in playerForms) {
            val layout = requireNotNull(preset.layout(form))
            for (show in listOf(false, true)) {
                val values = mapOf("showCover" to show, "lyricsHeight" to .16f, "backgroundColor" to "#202830")
                val parsed = parseMscsLayout(layout, values)
                val scene = MscsScene(parsed.background, mscsRenderElements(parsed.elements, values))
                assertTrue(scene.opening.barParticipates && scene.opening.sharedOnClose && !scene.opening.pageFade)
                assertEquals(show, PlayerSharedElement.ARTWORK in scene.opening.sharedElements)
                assertEquals(if (show) 4 else 3, scene.opening.sharedElements.size)
            }
        }
    }

    @Test fun blurLayerBudgetIncludesBackground() {
        val pack = classicPreset()
        val layout = pack.manifest.getJSONObject("layouts").getJSONObject("phonePortrait")
        layout.getJSONObject("background").put("blur", 8)
        val elements = layout.getJSONArray("elements")
        repeat(2) { elements.getJSONObject(it).put("blur", 8) }
        validateMscs(pack)
        elements.getJSONObject(2).put("blur", 8)
        assertTrue(runCatching { validateMscs(pack) }.exceptionOrNull() is IllegalArgumentException)
    }

    private val primary = PlayerStyle("source:a:one", "一", "bundled", sourceId = "a", preferred = true)
    private val other = PlayerStyle("source:b:two", "二", "bundled", sourceId = "b", forms = setOf("phonePortrait", "tabletPortrait"))
    private val styles = listOf(primary, other)

    @Test fun phoneNeverReselectsWhenTurning() {
        for (landscape in listOf(true, false)) {
            val slot = playerSlot(true, landscape)
            assertEquals("phone", slot)
            assertSame(other, resolvePlayer(styles, other.key, "a", slot).style)
        }
    }

    @Test fun followAndExplicitSelectionsAreIndependent() {
        assertSame(primary, resolvePlayer(styles, "default", "a", "phone").style)
        assertNull(resolvePlayer(styles, "default", "b", "phone").style)
        assertNull(resolvePlayer(styles, "host:classic", "a", "phone").style)
        assertSame(other, resolvePlayer(styles, other.key, "a", "phone").style)
    }

    @Test fun temporaryFallbackDoesNotChangeSelection() {
        assertEquals(PlayerFallback.UNAVAILABLE, resolvePlayer(emptyList(), other.key, "a", "phone").reason)
        assertEquals(PlayerFallback.UNSUPPORTED, resolvePlayer(styles, other.key, "a", playerSlot(false, true)).reason)
        assertSame(other, resolvePlayer(styles, other.key, "a", playerSlot(false, false)).style)
    }
}

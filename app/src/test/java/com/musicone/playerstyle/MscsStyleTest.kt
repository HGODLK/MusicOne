package com.musicone.playerstyle

import androidx.compose.ui.graphics.Color
import com.musicone.LyricDisplayContent
import com.musicone.LyricFontSize
import com.musicone.LyricRowAlign
import com.musicone.LyricStyleOverride
import com.musicone.PlayerLayoutMode
import com.musicone.TimedLyric
import com.musicone.lyricRowAlign
import com.musicone.lyricStyledLines
import com.musicone.lyricTypographyForWidth
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.styled
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsStyleTest {
    private fun pack(element: String, background: String = "#101010") = MscsArchive.read("""
        {"format":"musicone-player","schemaVersion":1,"id":"t.style","name":"样式",
         "settings":[{"key":"size","label":"字号","type":"slider","min":10,"max":40,"default":24},
                     {"key":"show","label":"翻译","type":"switch","default":true}],
         "layouts":{"phonePortrait":{"background":{"type":"solid","color":"$background"},"elements":[$element]}}}
    """.trimIndent().byteInputStream())

    private fun style(element: String, values: Map<String, Any> = emptyMap()) =
        parseMscsLayout(requireNotNull(mscsLayout(pack(element), "phonePortrait")), values).elements.single().style

    @Test fun oldElementsKeepClassicStyle() {
        assertEquals(HostElementStyle.None, style("""{"id":"a","type":"lyrics"}"""))
    }

    @Test fun styleResolvesBindingsAndClamps() {
        val values = mapOf("size" to 30f, "show" to false)
        val lyrics = style("""{"id":"a","type":"lyrics","style":{"fontSize":"${'$'}size","fontWeight":700,
            "lineHeight":9,"spacing":10,"align":"center","color":"#112233","unplayedColor":"#445566",
            "translation":"${'$'}show"}}""", values)
        assertEquals(Color(0xFF112233), lyrics.color)
        assertEquals(LyricStyleOverride(30f, 3.0f, 10f, 700, LyricRowAlign.CENTER, Color(0xFF445566), false), lyrics.lyrics)
        val art = style("""{"id":"a","type":"artwork","style":{"circle":true,"corner":4}}""")
        assertTrue(art.circle)
        assertEquals(4f, art.corner)
        assertEquals(HostElementAlign.RIGHT, style("""{"id":"a","type":"title","style":{"align":"right"}}""").align)
    }

    @Test fun wrongStyleValuesAreRejected() {
        listOf("""{"align":"middle"}""", """{"color":"red"}""", """{"fontSize":"big"}""", """{"translation":"yes"}""",
            """{"color":"@cover.unknown"}""", """{"color":"@cover.dark/200"}""", """{"fontSize":"${'$'}missing"}""").forEach {
            assertTrue(it, runCatching { pack("""{"id":"a","type":"title","style":$it}""") }
                .exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun coverColorsResolveFromPaletteWithOpacity() {
        val palette = mscsCoverPalette(IntArray(16) { 0xFF3060A0.toInt() })
        val layout = JSONObject("""{"contentColor":"@cover.onDark/50","elements":[]}""")
        val color = requireNotNull(parseMscsLayout(layout, palette).contentColor)
        assertEquals(.5f, color.alpha, .01f)
        assertNull(parseMscsLayout(layout, emptyMap()).contentColor)
        assertTrue(mscsUsesCover(pack("""{"id":"a","type":"title"}""", "@cover.dark")))
        assertFalse(mscsUsesCover(pack("""{"id":"a","type":"title"}""")))
        assertEquals(MSCS_COVER_COLORS.map { MSCS_COVER_PREFIX + it }.toSet(), palette.keys)
    }

    @Test fun coverTextStaysReadableForAnyCover() {
        val covers = buildList {
            for (r in 0..255 step 51) for (g in 0..255 step 51) for (b in 0..255 step 51)
                add(IntArray(16) { (0xFF shl 24) or (r shl 16) or (g shl 8) or b })
            // 黑白各半、单个亮色块。
            add(IntArray(16) { if (it < 8) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() })
            add(IntArray(16) { if (it == 0) 0xFFFFE000.toInt() else 0xFF101010.toInt() })
        }
        covers.forEach { field ->
            val p = mscsCoverPalette(field)
            fun c(name: String) = p.getValue(MSCS_COVER_PREFIX + name) as Int
            listOf("onDark" to "dark", "accentOnDark" to "dark", "onLight" to "light", "accentOnLight" to "light",
                "onAverage" to "average").forEach { (text, surface) ->
                assertTrue("$text ${Integer.toHexString(field[0])}", mscsContrast(c(text), c(surface)) >= MSCS_MIN_CONTRAST)
            }
        }
    }

    @Test fun lyricOverridesKeepUserPreferences() {
        val base = lyricTypographyForWidth(PlayerLayoutMode.COMPACT_SINGLE, 340f, LyricFontSize.MEDIUM)
        assertSame(base, base.styled(null, LyricFontSize.MEDIUM))
        assertSame(base, base.styled(LyricStyleOverride(align = LyricRowAlign.CENTER), LyricFontSize.MEDIUM))
        val styled = base.styled(LyricStyleOverride(fontSize = 20f, lineHeight = 1.5f), LyricFontSize.SMALL)
        assertEquals(17f, styled.activeSp, .01f)
        assertEquals(25.5f, styled.activeLineSp, .01f)
        val line = listOf(TimedLyric(0, "a", translation = "甲"))
        assertNull(lyricStyledLines(line, LyricDisplayContent.TRANSLATION, false).single().translation)
        assertNull(lyricStyledLines(line, LyricDisplayContent.ORIGINAL, true).single().translation)
        assertEquals("甲", lyricStyledLines(line, LyricDisplayContent.TRANSLATION, null).single().translation)
        assertEquals(LyricRowAlign.RIGHT, lyricRowAlign(true, LyricRowAlign.LEFT))
        assertEquals(LyricRowAlign.LEFT, lyricRowAlign(false, null))
    }
}

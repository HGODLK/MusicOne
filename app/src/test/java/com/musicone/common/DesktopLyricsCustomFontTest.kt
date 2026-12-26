package com.musicone

import org.junit.Assert.*
import org.junit.Test

class DesktopLyricsCustomFontTest {
    private fun record(id: String) = CustomFontRecord(id, id, "$id.ttf", 1, 1)
    private val imported = CustomFontConfig(records = listOf(record("a"), record("b")))
    private val lyricA = imported.copy(lyricFonts = mapOf(MusicOneScript.SC to CustomLyricSlot.Font("a")))

    @Test fun oldSansSerifChoiceBecomesDefaultWithTheSameFont() {
        assertEquals(DesktopLyricsFont.DEFAULT, DesktopLyricsFont.fromStored("sans_serif"))
        assertEquals(AppFontMode.DEFAULT, DesktopLyricsFont.DEFAULT.mode(AppFontMode.CLASSIC))
        assertEquals(AppFontMode.CLASSIC, DesktopLyricsFont.FOLLOW_APP.mode(AppFontMode.CLASSIC))
    }

    @Test fun editingLyricFontsOverridesEveryDesktopChoice() {
        for (font in DesktopLyricsFont.entries) {
            val next = DesktopLyricsConfig(font = font, customFontId = "b").afterCustomFontChange(imported, lyricA)
            assertEquals(DesktopLyricsFont.CUSTOM, next.font)
            assertNull(next.customFontId)
        }
    }

    @Test fun uiFontOverridesOnlyWhenLyricsFollowIt() {
        val ui = mapOf(MusicOneScript.SC to "a")
        val desktop = DesktopLyricsConfig(font = DesktopLyricsFont.SYSTEM)
        assertEquals(desktop, desktop.afterCustomFontChange(imported, imported.copy(uiFonts = ui)))
        val following = imported.copy(lyricFonts = mapOf(MusicOneScript.SC to CustomLyricSlot.FollowUi))
        assertEquals(DesktopLyricsFont.CUSTOM, desktop.afterCustomFontChange(following, following.copy(uiFonts = ui)).font)
    }

    @Test fun unrelatedChangesKeepDesktopFont() {
        val desktop = DesktopLyricsConfig(font = DesktopLyricsFont.CUSTOM, customFontId = "b")
        assertEquals(desktop, desktop.afterCustomFontChange(lyricA, lyricA.copy(clockFont = CustomClockFontBinding.System,
            fallback = CustomFontFallback.SYSTEM, records = lyricA.records + record("c"))))
    }

    @Test fun deletingFontsOnlyClearsWhatIsGone() {
        val own = DesktopLyricsConfig(font = DesktopLyricsFont.CUSTOM, customFontId = "b")
        assertEquals(own, own.afterCustomFontChange(lyricA, lyricA.removingRecord("a")))
        assertEquals(own.copy(customFontId = null), own.afterCustomFontChange(lyricA, lyricA.removingRecord("b")))
        assertEquals(DesktopLyricsFont.FOLLOW_APP, own.afterCustomFontChange(lyricA, CustomFontConfig()).font)
        val system = DesktopLyricsConfig(font = DesktopLyricsFont.SYSTEM)
        assertEquals(system, system.afterCustomFontChange(lyricA, lyricA.removingRecord("b")))
    }

    @Test fun clearingLyricFontsReturnsToFollowingTheApp() {
        val shared = DesktopLyricsConfig(font = DesktopLyricsFont.CUSTOM)
        assertEquals(DesktopLyricsFont.FOLLOW_APP, shared.afterCustomFontChange(lyricA, imported).font)
        val fixed = DesktopLyricsConfig(font = DesktopLyricsFont.DEFAULT)
        assertEquals(fixed, fixed.afterCustomFontChange(lyricA, imported))
    }

    @Test fun customChoiceAppearsOnlyWhenUsable() {
        assertFalse(DesktopLyricsFont.CUSTOM in DesktopLyricsConfig().fontChoices(imported))
        assertTrue(DesktopLyricsFont.CUSTOM in DesktopLyricsConfig().fontChoices(lyricA))
        assertTrue(DesktopLyricsFont.CUSTOM in DesktopLyricsConfig(customFontId = "b").fontChoices(imported))
        assertFalse(DesktopLyricsFont.CUSTOM in DesktopLyricsConfig(customFontId = "已删除").fontChoices(imported))
    }
}

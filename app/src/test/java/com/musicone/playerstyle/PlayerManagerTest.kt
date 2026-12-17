package com.musicone.playerstyle

import com.musicone.SettingsDestination
import com.musicone.SettingsNavigation
import com.musicone.pageTarget
import org.junit.Assert.*
import org.junit.Test

class PlayerManagerTest {
    private val classic = PlayerStyle("host:classic", "经典", "classic")
    private val follow = PlayerStyle("default", "跟随主音源", "default")
    private val phone = PlayerStyle("source", "手机", "bundled", forms = setOf("phonePortrait"),
        sourceId = "main", preferred = true, hasSettings = true)
    private val wide = PlayerStyle("wide", "横屏", "custom", forms = setOf("tabletLandscape"))
    private val styles = listOf(follow, classic, phone, wide)

    @Test fun phoneUsesOneChoiceAndAcceptsPortraitOnly() {
        for (landscape in listOf(true, false)) {
            val slot = playerSlot(true, landscape)
            assertEquals(listOf(follow, classic, phone, wide), playerManagerGroups(styles, "main", slot).values.flatten())
            assertEquals(follow, playerManagerChoice(styles, "main", slot, "default"))
        }
    }

    @Test fun tabletKeepsImportedButFiltersUnsupportedSources() {
        assertEquals(mapOf("内置" to listOf(classic), "已导入" to listOf(wide)), playerManagerGroups(styles, "main", playerSlot(false, false)))
        assertEquals(listOf(classic, wide), playerManagerGroups(styles, "main", playerSlot(false, true)).values.flatten())
        assertEquals(classic, playerManagerChoice(styles, "main", "tabletPortrait", wide.key))
    }

    @Test fun missingDefaultDoesNotHideOtherSources() {
        assertEquals(listOf(classic, phone, wide), playerManagerGroups(styles, "other", "phone").values.flatten())
        assertEquals(classic, playerManagerChoice(styles, "other", "phone", "default"))
    }

    @Test fun importedPlayersPutUsableOnesFirst() {
        val tall = wide.copy(key = "tall", forms = setOf("tabletPortrait"))
        val all = styles + tall
        assertEquals(listOf(tall, wide), playerManagerGroups(all, "main", "tabletPortrait")["已导入"])
        assertEquals(listOf(wide, tall), playerManagerGroups(all, "main", "tabletLandscape")["已导入"])
    }

    @Test fun importedPlayerOffersOnlyUsableTargets() {
        assertEquals(listOf("立即使用" to listOf("phone")), playerApplyTargets(true, playerForms))
        assertTrue(playerApplyTargets(true, setOf("tabletLandscape", "phoneLandscape")).isEmpty())
        assertTrue(playerApplyTargets(false, setOf("phonePortrait")).isEmpty())
        assertEquals(listOf("用于横屏"), playerApplyTargets(false, setOf("tabletLandscape")).map { it.first })
        assertEquals(listOf("横竖屏都使用", "用于横屏", "用于竖屏"), playerApplyTargets(false, playerForms).map { it.first })
        assertEquals(listOf("tabletLandscape", "tabletPortrait"), playerApplyTargets(false, playerForms).first().second)
    }

    @Test fun supportHintStaysReadable() {
        assertEquals("仅支持手机", playerSupportHint(setOf("phonePortrait", "phoneLandscape")))
        assertEquals("仅支持平板横屏", playerSupportHint(setOf("tabletLandscape")))
        assertEquals("缺少手机竖屏布局", playerSupportHint(setOf("phoneLandscape")))
    }

    @Test fun settingsReturnOneLevelAtATime() {
        val nav = SettingsNavigation()
        nav.openSettings()
        nav.openPlayerManager()
        nav.openPlayerSettings(phone)
        val outgoing = nav.pageTarget()
        assertTrue(outgoing.forward)
        nav.back()
        assertSame(phone, outgoing.player)
        assertNull(nav.settingsPlayer)
        assertFalse(nav.forward)
        assertEquals(SettingsDestination.PLAYER_MANAGER, nav.destination)
        nav.back()
        assertEquals(SettingsDestination.SETTINGS, nav.destination)
    }
}

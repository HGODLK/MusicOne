package com.musicone.playerstyle

import com.musicone.*
import com.musicone.playerpage.PlayerSharedElement
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MscsNavigationTest {
    @Test fun coverFlowKeepsVisibleCardsAndBoundsFastScrollPrefetch() {
        assertEquals(setOf(0), coverFlowWindow(0, 0, 1))
        val far = coverFlowWindow(50, 999, 1000)
        assertEquals(999, far.first())
        assertTrue(far.containsAll((47..53).toList()))
        assertTrue(far.all { it in 0 until 1000 })
        assertEquals(6, coverFlowWindow(50, 51, 100).intersect(coverFlowWindow(51, 52, 100)).size)
        assertTrue(coverFlowWindow(1000, 9000, 10000).size <= 10)
    }

    @Test fun viewportArtworkTransitionDefaultsToMorphAndRejectsUnknownModes() {
        val scope = MscsExtendedScope(emptyMap(), emptySet(), emptyMap())
        val json = JSONObject("""{"home":"main","pages":{"main":{"title":"菜单","source":"queue"}}}""")
        for (mode in listOf(null, "morph", "snap")) {
            if (mode != null) json.put("artworkTransition", mode)
            validateViewport(json, scope)
            assertEquals(mode == "snap", parseViewport(json, emptyMap()).snapArtwork)
        }
        for (invalid in listOf("fade", true, 1)) {
            json.put("artworkTransition", invalid)
            assertThrows(IllegalArgumentException::class.java) { validateViewport(json, scope) }
        }
    }

    @Test fun classicImportsAndKeepsBothFlightTargets() {
        val file = listOf(File("../测试播放器/播放器/GPT 6.3 Astra Classic iPod.mscs"), File("测试播放器/播放器/GPT 6.3 Astra Classic iPod.mscs")).first { it.isFile }
        val pack = file.inputStream().use { MscsArchive.read(it) }
        assertEquals(2, pack.manifest.getInt("schemaVersion"))
        val layout = mscsLayout(pack, "phonePortrait")!!
        val values = parseMscsSettings(pack.manifest).associate { it.key to it.defaultValue }
        assertEquals(1f, resolveMscsFloat(layout.opt("retainOnClose"), values))
        val parsed = parseMscsLayout(layout, values, setOf("playing"))
        val rendered = mscsSceneElements(parsed.elements, values, setOf("playing"), "phonePortrait")
        val scene = MscsScene(null, rendered)
        assertTrue(scene.opening.sharedOnClose)
        assertTrue(scene.opening.sharedElements.containsAll(listOf(PlayerSharedElement.ARTWORK, PlayerSharedElement.PLAY_PAUSE)))
        val screen = rendered.mapNotNull { it.spec.extras?.viewport }.single()
        val wheel = rendered.mapNotNull { it.spec.extras?.interaction }.single()
        assertEquals("nav:menu", wheel.sectorAt(0f, .8f)?.tap?.name)
        assertEquals("nav:home", wheel.sectorAt(350f, .8f)?.hold?.name)
        assertEquals(-3000L, wheel.sectorAt(270f, .8f)?.repeat?.seekMs)
        assertTrue(screen.pages.getValue("flow").flow)
        assertTrue(screen.snapArtwork)
        val home = screen.pages.getValue(screen.home)
        val firstFrame = requireNotNull(home.staticRows)
        assertTrue(firstFrame.rows.isNotEmpty())
        assertEquals(home.items.map { it.action }, firstFrame.rows.map { it.action })
        assertSame(firstFrame, home.staticRows)
        assertNull(screen.pages.getValue("flow").staticRows)
        val preview = requireNotNull(mscsPageCover(rendered))
        val legacy = rendered.map { node ->
            val extra = node.spec.extras
            if (extra?.viewport == null) node else node.copy(spec = node.spec.copy(
                extras = extra.copy(viewport = screen.copy(snapArtwork = false))))
        }
        assertNull(mscsPageCover(legacy))
        assertEquals(mscsMenuElements(legacy, "main"), mscsMenuElements(legacy, "main", interactive = true))
        for (id in listOf(null, "flow", "games")) assertTrue(rendered === mscsMenuElements(rendered, id))
        for (id in listOf("main", "music", "settings", "about", "help")) {
            assertSame(rendered, mscsMenuElements(rendered, id, interactive = true))
            val menu = mscsMenuElements(rendered, id, interactive = false)
            val cover = menu.single { it.shared == PlayerSharedElement.ARTWORK }
            assertEquals(preview.menuPreview("display", requireNotNull(screen.pages.getValue(id).artworkSlot)), cover.spec)
            assertEquals("display", cover.spec.relativeTo)
            assertTrue(cover.spec.x > .57f)
            assertTrue(menu.indexOf(cover) > menu.indexOfFirst { it.spec.id == "display" })
            assertEquals(rendered.single { it.shared == PlayerSharedElement.PLAY_PAUSE },
                menu.single { it.shared == PlayerSharedElement.PLAY_PAUSE })
        }
        assertFalse(layout.hostGesture("dismiss"))
        assertNull(mscsPageDrag(layout))
        for ((w,h) in listOf(320 to 540,360 to 720,412 to 846,480 to 960)) {
            fun rect(id: String, ref: MscsRect = MscsRect(0f,0f,w.toFloat(),h.toFloat())): MscsRect {
                val spec = rendered.single { it.spec.id == id }.spec
                val size = mscsOwnSize(spec, ref.width, ref.height, w, h, 1f)
                return mscsElementRect(spec, MscsSize(size.width!!.toFloat(), size.height!!.toFloat()), ref, 1f)
            }
            val lcd = rect("lcd")
            val wheelRect = rect("rim")
            assertTrue(lcd.bottom < wheelRect.top)
            assertTrue(rect("artwork", lcd).right < rect("title", lcd).left)
            assertTrue(rect("playPause", wheelRect).top > rect("center", wheelRect).bottom)
            assertTrue(rect("playPause", wheelRect).bottom <= wheelRect.bottom)
        }
    }

    @Test fun stackAndCloseAreIndependent() {
        val nav = MscsNavigation()
        nav.home("main")
        nav.top!!.cursor = 3
        nav.push("albums")
        nav.top!!.first = 8
        nav.top!!.cursor = 10
        nav.push("albums","album")
        nav.close(true)
        assertEquals(3, nav.stack.size)
        nav.back()
        assertEquals(8,nav.top!!.first)
        assertEquals(10,nav.top!!.cursor)
        nav.back()
        assertEquals(3,nav.top!!.cursor)
        nav.close(false)
        assertNull(nav.top)
        assertEquals("playing",nav.mode)
        repeat(40) { nav.push("main") }
        assertEquals(24, nav.stack.size)
        nav.playing()
        assertTrue(nav.stack.isEmpty())
    }

    @Test fun navigationResolvesLiveCollectionsWithoutChangingQueue() {
        val tracks = listOf("一","二","三").map {
            MusicTrack(it, MusicSource.LOCAL, it, "歌手", if (it == "三") "另一张" else "唱片", 1000,0,0,"","")
        }
        val catalog = MscsMenuCatalog(tracks.take(1), LibrarySnapshot(tracks), null, setOf("二"))
        fun page(source: String) = MscsMenuPage(source,source,emptyList())
        val albums = catalog.rows(page("albums"),null)
        assertEquals(2,albums.rows.size)
        assertEquals(tracks.take(2),catalog.rows(page("albums"),albums.rows.single { it.label == "唱片" }.key).tracks)
        assertEquals(tracks.take(1),catalog.rows(page("queue"),null).tracks)
        assertEquals(listOf(tracks[1]),catalog.rows(page("favorites"),null).tracks)
        assertEquals(tracks,catalog.rows(page("artists"),"歌手").tracks)
    }

    @Test fun menuReferencesAreValidated() {
        val bad = JSONObject("""{"home":"main","pages":{"main":{"title":"菜单","items":[{"label":"进入","action":"push:missing"}]}}}""")
        assertThrows(IllegalArgumentException::class.java) {
            validateViewport(bad, MscsExtendedScope(emptyMap(),emptySet(),emptyMap()))
        }
    }

    @Test fun legacyFieldsTranslateToOpenPanes() {
        val scope = MscsExtendedScope(emptyMap(), emptySet(), emptyMap())
        val legacy = JSONObject("""{"home":"main","pages":{
            "main":{"title":"菜单","split":true,"sharedArtwork":true,"items":[{"label":"队列","action":"push:flow"}]},
            "flow":{"title":"封面","source":"albums","coverFlow":true}}}""")
        validateViewport(legacy, scope)
        val old = parseViewport(legacy, emptyMap())
        val main = old.pages.getValue("main")
        assertEquals(MscsPaneRect(.785f, .412f, .30f, .41f), main.artworkSlot)
        assertFalse(requireNotNull(main.preview).cover)
        assertFalse(main.placed)
        assertTrue(old.pages.getValue("flow").list.carousel)

        val open = JSONObject("""{"home":"main","modeBindings":{"playing":{"next":"next","previous":"previous"}},"pages":{
            "main":{"title":"菜单","header":false,"list":{"x":0.3,"y":0.5,"width":0.6,"height":1},
              "preview":{"x":0.8,"y":0.5,"width":0.4,"height":1,"cover":true,"tilt":0},
              "artworkSlot":{"x":0.2,"y":0.3,"width":0.2,"height":0.2},"items":[{"label":"浏览","action":"push:flow"}]},
            "flow":{"title":"封面","source":"albums","list":{"layout":"carousel","tilt":40,"spacing":0.4,"shrink":0.1,"background":"#202020"}}}}""")
        validateViewport(open, scope)
        val spec = parseViewport(open, emptyMap())
        val page = spec.pages.getValue("main")
        assertTrue(page.placed)
        assertFalse(page.header)
        assertEquals(MscsPaneRect(.2f, .3f, .2f, .2f), page.artworkSlot)
        assertTrue(requireNotNull(page.preview).cover)
        assertEquals("next", spec.modeBindings.getValue("playing").getValue("next"))
        val flow = spec.pages.getValue("flow").list
        assertEquals(40f, flow.tilt)
        assertNotNull(flow.background)

        for (bad in listOf(
            """{"home":"m","pages":{"m":{"title":"t","source":"albums","list":{"layout":"carousel"},"artworkSlot":{"x":0.5}}}}""",
            """{"home":"m","pages":{"m":{"title":"t","source":"albums","list":{"layout":"grid"}}}}""",
            """{"home":"m","modeBindings":{"menu":{"next":"next"}},"pages":{"m":{"title":"t","source":"albums"}}}""",
        )) assertThrows(IllegalArgumentException::class.java) { validateViewport(JSONObject(bad), scope) }
    }

    @Test fun rotateSectorsAreFreeFormAndLegacyKeysStillWork() {
        val free = parseInteraction(JSONObject("""{"rotate":{"step":15,"sectors":[
            {"from":300,"to":60,"tap":"playPause"},{"from":60,"to":180,"inner":0.6,"hold":"next","repeat":"seek:2"}]}}"""), emptyMap())!!
        assertEquals("playPause", free.sectorAt(10f, .9f)?.tap?.name)
        assertEquals("playPause", free.sectorAt(310f, .9f)?.tap?.name)
        assertEquals("next", free.sectorAt(100f, .9f)?.hold?.name)
        assertNull(free.sectorAt(100f, .3f))
        assertNull(free.sectorAt(200f, .9f))
        val legacy = parseInteraction(JSONObject("""{"rotate":{"top":"nav:menu","leftRepeat":"seek:-3"}}"""), emptyMap())!!
        assertEquals("nav:menu", legacy.sectorAt(20f, .5f)?.tap?.name)
        assertEquals(-3000L, legacy.sectorAt(260f, .5f)?.repeat?.seekMs)
        assertNull(legacy.sectorAt(100f, .5f))
    }

    @Test fun idleActionsResolveSettingsAndSkipDisabled() {
        val layout = JSONObject("""{"onIdle":[{"afterSeconds":"${'$'}idle","do":"nav:playing"},{"after":0,"do":"run:dim"},{"after":2000,"do":["on:dim","haptic:light"]}]}""")
        val settings = mapOf("idle" to JSONObject("""{"key":"idle","type":"slider","min":0,"max":60,"default":30}"""))
        validateMscsIdleActions(layout, "布局", settings)
        val parsed = parseMscsIdleActions(layout, mapOf("idle" to 30f))
        assertEquals(listOf(2000L, 30000L), parsed.map { it.afterMs })
        assertEquals(2, parsed.first().actions.size)
        assertTrue(parseMscsIdleActions(layout, mapOf("idle" to 0f)).none { it.afterMs == 0L })
        for (bad in listOf("""{"onIdle":[{"do":"nav:playing"}]}""", """{"onIdle":[{"after":1,"afterSeconds":1,"do":"next"}]}""",
            """{"onIdle":[{"after":1000,"do":"bogus"}]}""", """{"onIdle":{}}"""))
            assertThrows(IllegalArgumentException::class.java) { validateMscsIdleActions(JSONObject(bad), "布局", settings) }
    }
}

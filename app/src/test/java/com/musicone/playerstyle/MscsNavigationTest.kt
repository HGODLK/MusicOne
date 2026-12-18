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
        assertEquals("nav:menu", wheel.actions["top"]?.name)
        assertEquals("nav:home", wheel.actions["topHold"]?.name)
        assertEquals(-3000L, wheel.actions["leftRepeat"]?.seekMs)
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
            assertEquals(preview, cover.spec)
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
        fun page(source: String) = MscsMenuPage(source,source,emptyList(),false,false,emptyMap())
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
}

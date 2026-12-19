package com.musicone.playerstyle

import androidx.compose.ui.graphics.Color
import com.musicone.MusicTrack
import com.musicone.PlayerWarmupTrack
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 宿主为数据播放器兜底的规则：存取一致、颜色表、默认手势、封面邻张与歌词窗口。 */
class MscsHostRulesTest {
    private fun manifest(body: String, extra: String = "", layout: String = "") = JSONObject("""{"format":"musicone-player",
        "schemaVersion":1,"id":"rules","name":"规则","version":"1"$extra,"layouts":{"phonePortrait":{"elements":[$body]$layout}}}""")

    private fun element(type: String, body: String = "") =
        """{"id":"$type","type":"$type","x":0.5,"y":0.5,"widthDp":100,"heightDp":100${if (body.isEmpty()) "" else ",$body"}}"""

    private fun layout(json: JSONObject) = json.getJSONObject("layouts").getJSONObject("phonePortrait")

    private fun accept(json: JSONObject) = json.also { validateMscs(MscsPackage(it, emptyMap())) }

    @Test fun severalConditionsSurviveSaveAndReload() {
        val root = Files.createTempDirectory("mscs-rules").toFile()
        try {
            val store = MscsStore(root)
            val text = """"visibleWhen":["@lyrics","!@paused"]"""
            store.save(MscsPackage(manifest(element("title", text)), emptyMap()))
            val loaded = store.load("rules")
            // 编辑后再存一次，写法已经是合并过的一行，仍要认得。
            store.save(loaded)
            val condition = layout(store.load("rules").manifest).getJSONArray("elements").getJSONObject(0).getString("visibleWhen")
            assertTrue(mscsVisible(condition, emptyMap(), setOf("lyrics", "playing")))
            assertFalse(mscsVisible(condition, emptyMap(), setOf("lyrics", "paused")))
            assertFalse(File(root, "quarantine").listFiles().orEmpty().isNotEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectedPackageLeavesThePreviousOneInPlace() {
        val root = Files.createTempDirectory("mscs-rules").toFile()
        try {
            val store = MscsStore(root)
            store.save(MscsPackage(manifest(element("title")), emptyMap()))
            assertThrows(IllegalArgumentException::class.java) {
                store.save(MscsPackage(manifest(element("title", """"visibleWhen":["@lyrics","@unknown"]""")), emptyMap())) }
            assertEquals("规则", store.load("rules").manifest.getString("name"))
        } finally { root.deleteRecursively() }
    }

    @Test fun namedColorsFollowDarkMode() {
        val colors = ""","colors":{"ink":{"light":"#101010","dark":"#F0F0F0"},"accent":"#FF0000"}"""
        val json = accept(manifest(element("title", """"style":{"color":"@color.ink/50"}"""), colors))
        fun ink(dark: Boolean) = parseMscsColor("@color.ink", mscsColorValues(json, emptyMap(), dark))
        assertEquals(Color(0xFF101010), ink(false))
        assertEquals(Color(0xFFF0F0F0), ink(true))
        assertEquals(.5f, parseMscsColor("@color.accent/50", mscsColorValues(json, emptyMap(), true))!!.alpha, .01f)
        assertThrows(IllegalArgumentException::class.java) {
            accept(manifest(element("title", """"style":{"color":"@color.none"}"""), colors)) }
        assertThrows(IllegalArgumentException::class.java) { accept(manifest(element("title"), ""","colors":{"ink":{"light":"#000"}}""")) }
    }

    @Test fun hostFlagsYieldToOwnSwitches() {
        accept(manifest(element("title", """"states":{"dark":{"opacity":0.5},"seeking":{"opacity":1}}""")))
        // 清单自己的同名开关仍可操作；宿主状态不能被操作。
        accept(manifest(element("title", """"tap":"toggle:dark""""), ""","states":[{"key":"dark"}]"""))
        assertThrows(IllegalArgumentException::class.java) { accept(manifest(element("title", """"tap":"toggle:dark""""))) }
    }

    @Test fun lyricsGestureIsProvidedUnlessDeclined() {
        val body = element("artwork", """"states":{"lyrics":{"opacity":0.5}}""")
        val own = mscsPageDrag(layout(accept(manifest(body))))!!
        assertEquals("lyrics", own.state)
        assertTrue(own.hostDefault)
        assertNull(mscsPageDrag(layout(accept(manifest(body, layout = ""","drag":false""")))))
        assertNull(mscsPageDrag(layout(accept(manifest(element("artwork"))))))
    }

    @Test fun coverNeighborsNeverRepeat() {
        val queue = (0..3).map { PlayerWarmupTrack.copy(id = "t$it") }
        fun ids(current: Int, first: MusicTrack?, forward: Boolean, count: Int) =
            mscsCoverNeighbors(queue, "t$current", first, forward, count).map { it.id }
        assertEquals(listOf("t1", "t2", "t3"), ids(0, queue[1], true, 5))
        assertEquals(listOf("t3", "t2"), ids(0, queue[3], false, 2))
        assertTrue(ids(0, null, true, 4).isEmpty())
    }

    /** 布局放在单独文件里时，读某一张布局也要认识清单的颜色表。 */
    @Test fun separateLayoutFilesKnowTheColorTable() {
        val json = manifest("", ""","colors":{"ink":{"light":"#000000","dark":"#FFFFFF"}}""")
        json.put("layouts", JSONObject().put("phonePortrait", "layouts/a.json"))
        val file = """{"background":[{"type":"solid","color":"@color.ink"}],"elements":[${element("title", """"style":{"color":"@color.ink/60"}""")}]}"""
        val pack = MscsPackage(json, mapOf("layouts/a.json" to file.toByteArray()))
        validateMscs(pack)
        assertNotNull(mscsLayout(pack, "phonePortrait"))
    }

    @Test fun lyricListAlwaysCoversItsWindow() {
        for (window in listOf(40f, 300f, 700f)) for (focus in listOf(0f, .2f, .36f, .5f, 1f)) {
            val height = mscsLyricListHeight(window, focus, 1f)
            val top = window * focus - height * MSCS_LYRIC_FOCUS
            assertTrue("$window/$focus", top <= 0f && top + height >= window)
        }
    }

    /** 仓库里的测试播放器逐个完整读一遍，并把各形态与常见状态都解析一次。 */
    @Test fun importsRequireVisibleRootCoverInEveryDeclaredForm() {
        fun check(body: String) = MscsPackage(accept(manifest(body)),emptyMap()).forPlayerImport()
        fun reject(body: String) {
            val error = assertThrows(IllegalArgumentException::class.java) { check(body) }
            assertTrue(error.message.orEmpty(),error.message.orEmpty().contains("可飞入"))
        }
        reject(element("title"))
        reject(element("artwork", """"opacity":0"""))
        reject(element("artwork", """"visibleWhen":"@playing""""))
        val nested = element("stack", """"elements":[{"id":"nested","type":"artwork","heightDp":80}]""")
        reject(nested)
        val pack = check(nested + "," + element("artwork"))
        assertTrue(pack.manifest.getBoolean(ROOT_ARTWORK_ONLY))
        val json = layout(pack.manifest)
        fun target(rootOnly: Boolean) = MscsLayoutCache(json,emptyMap(),"phonePortrait",rootOnly)
            .of(setOf("playing")).elements.single { it.shared == com.musicone.playerpage.PlayerSharedElement.ARTWORK }.spec.id
        assertEquals("artwork",target(true))
        assertEquals("nested",target(false))
        val mixed = manifest(element("artwork"))
        mixed.getJSONObject("layouts").put("tabletLandscape","layouts/no-cover.json")
        val asset = layout(manifest(element("title"))).toString().toByteArray()
        val bad = MscsPackage(mixed,mapOf("layouts/no-cover.json" to asset))
        assertTrue(assertThrows(IllegalArgumentException::class.java) { bad.forPlayerImport() }.message.orEmpty().contains("tabletLandscape"))
    }

    @Test fun maintainedPlayersLoad() {
        val root = File("../测试播放器/播放器")
        val packs = root.listFiles().orEmpty().filter { file -> file.extension == "mscs" }
        assertTrue("没有找到测试播放器", packs.isNotEmpty())
        packs.forEach { file ->
            val pack = runCatching { file.inputStream().use(MscsArchive::read) }.getOrElse { throw AssertionError("${file.name}：${it.message}", it) }
            pack.forPlayerImport()
            for (form in MSCS_LAYOUT_FORMS) if (pack.manifest.getJSONObject("layouts").has(form))
                for (dark in listOf(false, true)) for (lyrics in listOf(false, true)) {
                    val values = mscsColorValues(pack.manifest, emptyMap(), dark)
                    val active = buildSet { add("playing"); if (lyrics) add("lyrics"); if (dark) add("dark") }
                    val parsed = parseMscsLayout(requireNotNull(mscsLayout(pack, form)), values, active)
                    assertTrue("${file.name} $form", mscsSceneElements(parsed.elements, values, active, form).isNotEmpty())
                }
        }
    }
}

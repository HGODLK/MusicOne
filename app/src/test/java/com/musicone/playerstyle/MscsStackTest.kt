package com.musicone.playerstyle

import androidx.compose.ui.geometry.Rect
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 自动排版：尺寸分配、对齐、隐藏、两端一致，以及写法校验。 */
class MscsStackTest {
    private val density = 2f

    private fun accept(elements: String): JSONObject {
        val json = JSONObject("""{"format":"musicone-player","schemaVersion":1,"id":"s","name":"s",
            "states":[{"key":"big"}],"layouts":{"phonePortrait":{"elements":[$elements]}}}""")
        validateMscs(MscsPackage(json, emptyMap()))
        return json.getJSONObject("layouts").getJSONObject("phonePortrait")
    }

    private fun reject(elements: String, vararg words: String) {
        val message = assertThrows(IllegalArgumentException::class.java) { accept(elements) }.message.orEmpty()
        words.forEach { assertTrue("“$message”里应当有 $it", it in message) }
    }

    private fun scene(layout: JSONObject, active: Set<String>) =
        mscsRenderElements(parseMscsLayout(layout, emptyMap(), active).elements, emptyMap(), active)

    /** 以 dp 为单位返回各元素的框；按内容撑开的元素大小由 [natural] 给出。 */
    private fun solve(layout: JSONObject, width: Float, height: Float, active: Set<String> = emptySet(),
        natural: Map<String, Pair<Float, Float>> = emptyMap()): Map<String, Rect> {
        val specs = scene(layout, active).map { it.spec }
        val sizes = specs.map { spec -> natural[spec.id]?.let { MscsSize(it.first * density, it.second * density) } ?: MscsSize(0f, 0f) }
        return resolveMscsRects(specs, sizes, width * density, height * density, density).mapIndexed { index, rect ->
            specs[index].id to dp(Rect(rect.left, rect.top, rect.right, rect.bottom)) }.toMap()
    }

    private fun dp(rect: Rect) = Rect(rect.left / density, rect.top / density, rect.right / density, rect.bottom / density)

    private val page = """{"id":"page","type":"stack","x":0.5,"y":0.5,"width":1,"height":1,"gap":10,"paddingX":20,"paddingY":30,"elements":[
        {"id":"head","type":"shape","shape":"rect","heightDp":60},
        {"id":"words","type":"lyrics","grow":1,"minHeightDp":100},
        {"id":"foot","type":"shape","shape":"rect","heightDp":80,"states":{"big":{"heightDp":200,"stiffness":300}}}]}"""

    @Test fun lyricsYieldWhenTheFooterGrowsInEveryForm() {
        val layout = accept(page)
        // 手机竖屏、手机横屏（两个方向尺寸相同）、平板竖横。
        for ((w, h) in listOf(411f to 914f, 914f to 411f, 800f to 1280f, 1280f to 800f)) {
            val small = solve(layout, w, h)
            val big = solve(layout, w, h, setOf("big"))
            assertEquals(h - 60 - 20 - 60 - 80, small.getValue("words").height, 1f)
            assertEquals(maxOf(100f, h - 60 - 20 - 60 - 200), big.getValue("words").height, 1f)
            assertEquals(w - 40, small.getValue("words").width, 1f)
            assertEquals(h - 30, small.getValue("foot").bottom, 1f)
            assertEquals(small.getValue("words").top, big.getValue("words").top, .01f)
            for (rects in listOf(small, big)) {
                assertEquals(10f, rects.getValue("foot").top - rects.getValue("words").bottom, .6f)
                assertEquals(10f, rects.getValue("words").top - rects.getValue("head").bottom, .6f)
            }
        }
    }

    @Test fun fixedSizesOverflowInsteadOfShrinking() {
        val rects = solve(accept(page), 411f, 200f, setOf("big"))
        assertEquals(60f, rects.getValue("head").height, .01f)
        assertEquals(100f, rects.getValue("words").height, .01f)
        assertEquals(200f, rects.getValue("foot").height, .01f)
        assertTrue(rects.getValue("foot").bottom > 200f)
    }

    @Test fun growHonoursLimits() {
        fun share(free: Float, vararg items: MscsGrowItem) = mscsDistribute(free, items.toList())
        fun item(weight: Float, min: Float = 0f, max: Float = Float.MAX_VALUE) = MscsGrowItem(weight, min, max)
        assertEquals(listOf(100f, 200f), share(300f, item(1f), item(2f)))
        assertEquals(listOf(50f, 250f), share(300f, item(1f, max = 50f), item(2f)))
        assertEquals(listOf(180f, 60f, 60f), share(300f, item(1f, min = 180f), item(1f), item(1f)))
        assertEquals(listOf(30f, 0f), share(-40f, item(1f, min = 30f), item(1f)))
        // 上下限互相打架时听下限的。
        assertEquals(80f, MscsLimits(minWidthDp = 40f, maxWidthDp = 20f).width(10f, 2f), 0f)
    }

    @Test fun contentHugsAndAligns() {
        val chip = accept("""{"id":"chip","type":"stack","direction":"horizontal","x":1,"y":0,"anchor":"topRight","gap":6,"paddingX":12,"paddingY":8,
            "elements":[{"id":"icon","type":"shape","widthDp":16,"heightDp":16},{"id":"name","type":"title","maxWidthDp":120},
            {"id":"tag","type":"text","text":"a","alignSelf":"end","dy":-2}]},
            {"id":"face","type":"shape","relativeTo":"chip","x":0.5,"y":0.5,"width":1,"height":1}""")
        val rects = solve(chip, 400f, 800f, natural = mapOf("name" to (300f to 24f), "tag" to (20f to 10f)))
        val box = rects.getValue("chip")
        assertEquals(12 + 16 + 6 + 120 + 6 + 20 + 12f, box.width, .01f)
        assertEquals(24f + 16f, box.height, .01f)
        assertEquals(400f, box.right, .01f)
        assertEquals(box.center, rects.getValue("face").center)
        assertEquals(box.center.y, rects.getValue("icon").center.y, .01f)
        assertEquals(box.bottom - 8f - 2f, rects.getValue("tag").bottom, .01f)
    }

    @Test fun hiddenItemsLeaveNoGap() {
        val layout = accept("""{"id":"s","type":"stack","x":0,"y":0,"anchor":"topLeft","widthDp":100,"gap":10,"elements":[
            {"id":"a","type":"shape","heightDp":20},{"id":"b","type":"shape","heightDp":30,"visibleWhen":"!@big"},
            {"id":"inner","type":"stack","visibleWhen":"!@big","elements":[{"id":"deep","type":"shape","widthDp":9,"heightDp":5}]},
            {"id":"c","type":"shape","heightDp":40}]}""")
        val all = solve(layout, 400f, 800f)
        val less = solve(layout, 400f, 800f, setOf("big"))
        assertEquals(20 + 30 + 5 + 40 + 30f, all.getValue("s").height, .01f)
        assertEquals(20 + 10 + 40f, less.getValue("s").height, .01f)
        assertEquals(30f, less.getValue("c").top, .01f)
        assertEquals(setOf("s", "a", "c"), less.keys)
    }

    @Test fun arrangesAndNegativeGap() {
        fun tops(arrange: String, height: Int = 200, gap: Int = 0) = solve(accept("""{"id":"s","type":"stack","x":0,"y":0,"anchor":"topLeft",
            "widthDp":50,"heightDp":$height,"gap":$gap,"arrange":"$arrange","elements":[{"id":"a","type":"shape","heightDp":40},
            {"id":"b","type":"shape","heightDp":40}]}"""), 400f, 800f).let { listOf(it.getValue("a").top, it.getValue("b").top) }
        assertEquals(listOf(0f, 40f), tops("start"))
        assertEquals(listOf(60f, 100f), tops("center"))
        assertEquals(listOf(120f, 160f), tops("end"))
        assertEquals(listOf(0f, 160f), tops("spaceBetween"))
        assertEquals(listOf(30f, 130f), tops("spaceAround"))
        assertEquals(listOf(40f, 120f), tops("spaceEvenly"))
        assertEquals(listOf(0f, 10f), tops("start", gap = -30))
        // 放不下时留白类排法退回从头排。
        assertEquals(listOf(0f, 40f), tops("spaceBetween", height = 60))
    }

    /** 拖动两端的位置必须与两个状态各自静止时完全相同。 */
    @Test fun dragEndpointsMatchRestingLayouts() {
        val layout = accept(page)
        val off = scene(layout, emptySet())
        val travel = MscsTravel(MscsDragSpec("big", "up"), false, 100f, 1f)
        val specs = mscsPreviewElements(off, scene(layout, setOf("big")), travel, off.map { it.spec.id }).map { it.spec }
        val base = MscsRect(0f, 0f, 822f, 1828f)
        for ((open, active) in listOf(false to emptySet(), true to setOf("big"))) {
            val stacks = mscsEndpointStacks(specs, density, open) { _, _, _, _ -> MscsSize(0f, 0f) }
            val ends = mscsPreviewRects(specs, base, density, open, stacks = stacks) { MscsSize(0f, 0f) }
            solve(layout, 411f, 914f, active).forEach { (id, rect) -> assertEquals("$id $open", rect, dp(ends.getValue(id))) }
        }
    }

    /** 被推着走的元素与变化的元素用同一套过渡，不会一快一慢。 */
    @Test fun pushedNeighboursShareTheTiming() {
        val layout = accept(page)
        fun nodes(active: Set<String>) = scene(layout, active).map { MscsStageNode(it.spec.id, it) }
        val timings = mscsStageTimings(nodes(emptySet()), nodes(setOf("big")))
        assertEquals(MscsSpring(300f, null), timings["foot"]?.spring)
        assertEquals(timings["foot"], timings["words"])
    }

    @Test fun mistakesAreExplained() {
        fun stack(child: String, more: String = "") = """{"id":"s","type":"stack","width":1$more,"elements":[$child]}"""
        reject(stack("""{"id":"a","type":"shape","grow":1}"""), "grow", "heightDp")
        reject(stack("""{"id":"a","type":"shape","grow":1,"heightDp":10}""", ""","height":1"""), "grow", "选一个")
        reject(stack("""{"id":"a","type":"artwork"}"""), "artwork", "heightDp")
        reject(stack("""{"id":"a","type":"title","x":0.5}"""), "dx")
        reject(stack("""{"id":"a","type":"title","relativeTo":"s"}"""), "relativeTo")
        reject("""{"id":"s","type":"stack","style":{"background":"#FFFFFF"},"elements":[{"id":"a","type":"title"}]}""", "style", "shape")
        reject("""{"id":"s","type":"stack","relativeTo":"a","elements":[{"id":"a","type":"title"}]}""", "循环")
        reject("""{"id":"a","type":"title"},{"id":"s","type":"stack","elements":[{"id":"a","type":"title"}]}""", "重复")
        reject("""{"id":"t","type":"title","minWidthDp":50,"maxWidthDp":20}""", "minWidthDp", "maxWidthDp")
        reject(stack("""{"id":"a","type":"title"}""", ""","arrange":"left""""), "arrange", "left")
        reject("""{"id":"g","type":"group","widthDp":90,"heightDp":90,"elements":[{"id":"s","type":"stack","elements":[
            {"id":"p","type":"playPause","widthDp":40,"heightDp":40}]}]}""", "播放键", "最外层")
    }

    /** 保存时的规范化会补字段，再次读取必须仍能通过。 */
    @Test fun validatedLayoutStaysValid() {
        accept(accept(page).getJSONArray("elements").toString().removeSurrounding("[", "]"))
    }

    @Test fun maintainedPlayersGainNothing() {
        File("../测试播放器/播放器").listFiles().orEmpty().filter { it.extension == "mscs" }.forEach { file ->
            val pack = file.inputStream().use(MscsArchive::read)
            for (form in MSCS_LAYOUT_FORMS) if (pack.manifest.getJSONObject("layouts").has(form)) {
                fun check(spec: MscsElementSpec) {
                    assertTrue(file.name, spec.limits == null && spec.stack == null && spec.flow == null)
                    assertTrue(file.name, spec.extras?.timings.orEmpty().values.all { it.spring == null } && spec.extras?.leaves.orEmpty().isEmpty())
                    spec.extras?.children?.forEach(::check)
                }
                parseMscsLayout(requireNotNull(mscsLayout(pack, form)), mscsColorValues(pack.manifest, emptyMap(), false),
                    setOf("playing", "lyrics")).elements.forEach(::check)
            }
        }
    }

    @Test fun aspectRatioKeepsShapeAloneAndInsideStacks() {
        fun own(body: String, w: Float, h: Float, active: Set<String> = emptySet()): Pair<Float, Float> {
            val spec = scene(accept("""{"id":"a","type":"artwork",$body}"""), active).single().spec
            return mscsOwnSize(spec, w * density, h * density, (w * density).toInt(), (h * density).toInt(), density)
                .let { it.width!! / density to it.height!! / density }
        }
        assertEquals(200f to 100f, own(""""widthDp":200,"aspectRatio":2""", 400f, 800f))
        assertEquals(150f to 300f, own(""""heightDp":300,"aspectRatio":0.5""", 400f, 800f))
        assertEquals("框里取最大", 120f to 120f, own(""""widthDp":300,"heightDp":120,"aspectRatio":1""", 400f, 800f))
        assertEquals("推出来的一边放不下时整体缩小", 300f to 300f, own(""""width":1,"aspectRatio":1""", 800f, 300f))
        assertEquals("上限", 160f to 80f, own(""""width":1,"maxHeightDp":80,"aspectRatio":2""", 400f, 800f))
        assertEquals("下限", 120f to 60f, own(""""widthDp":50,"minHeightDp":60,"aspectRatio":2""", 400f, 800f))
        assertEquals("状态里覆盖", 200f to 50f, own(""""widthDp":200,"aspectRatio":2,"states":{"big":{"aspectRatio":4}}""", 400f, 800f, setOf("big")))

        // 竖排里铺满宽度推出高度；空间不够时给写死的让位，按比例缩小并居中。
        val layout = accept("""{"id":"p","type":"stack","width":1,"height":1,"anchor":"topLeft","elements":[
            {"id":"cover","type":"artwork","aspectRatio":1},{"id":"bar","type":"progress","heightDp":100}]}""")
        val tall = solve(layout, 400f, 800f)
        assertEquals(Rect(0f, 0f, 400f, 400f), tall.getValue("cover"))
        val low = solve(layout, 800f, 400f)
        assertEquals(Rect(250f, 0f, 550f, 300f), low.getValue("cover"))
        assertEquals(400f, low.getValue("bar").bottom, .01f)

        // 横排没写高度：封面写了宽度，外框高度跟着比例走。
        val row = solve(accept("""{"id":"r","type":"stack","direction":"horizontal","anchor":"topLeft","elements":[
            {"id":"c","type":"artwork","widthDp":90,"aspectRatio":1.5}]}"""), 400f, 800f)
        assertEquals(Rect(0f, 0f, 90f, 60f), row.getValue("r"))

        reject("""{"id":"t","type":"title","aspectRatio":1}""", "aspectRatio", "title")
        reject("""{"id":"t","type":"artwork","aspectRatio":-1}""", "宽除以高")
    }
}

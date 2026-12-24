package com.musicone.playerstyle.preview

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import com.musicone.playerstyle.MSCS_ELEMENT_TAG
import com.musicone.playerstyle.draft.children
import com.musicone.playerstyle.mscsContrast
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** 一个元素在页面上的实际位置（像素）；[path] 是“分组id/元素id”。 */
internal data class PreviewElement(val path: String, val spec: JSONObject, val box: Rect, val truncated: Boolean? = null, val contrast: Float? = null, val layoutBox: Rect = box) {
    val type: String get() = spec.optString("type")
}

/** 元素的实际位置与提示。提示不等于错误：封面上叠字、贴边出血都可能是有意的。 */
internal class PreviewReport(private val elements: List<PreviewElement>, private val width: Float, private val height: Float, private val density: Float, private val script: JSONObject? = null, private val signals: JSONObject? = null) {

    /** 在正常画面取色完成后叠加，避免调试线影响对比度检查。 */
    fun outline(bitmap: Bitmap): Bitmap {
        val output = if (bitmap.isMutable) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = android.graphics.Canvas(output)
        val paint = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE }
        fun box(rect: Rect, color: Int, width: Float) {
            paint.color = color
            paint.strokeWidth = density * width
            canvas.drawRect(rect.left, rect.top, rect.right, rect.bottom, paint)
        }
        for (element in elements) {
            box(element.layoutBox, 0xCC00CCFF.toInt(), 2f)
            box(element.box, 0xEEFF8020.toInt(), 1f)
        }
        return output
    }

    fun withContrast(bitmap: Bitmap) = PreviewReport(elements.map { element ->
        if (element.type in TEXTS) element.copy(contrast = textContrast(bitmap, element.box)) else element }, width, height, density, script, signals)

    fun json(): JSONObject = JSONObject().put("signals", signals).put("script", script).put("pageDp", JSONArray(listOf((width / density).roundToInt(), (height / density).roundToInt())))
        .put("elements", JSONArray(elements.map { element ->
            val box = element.layoutBox
            val visual = element.box
            JSONObject().put("id", element.path).put("type", element.type)
                .put("dp", JSONArray(listOf(box.left, box.top, box.width, box.height).map { (it / density).roundToInt() }))
                .put("boundsDp", JSONArray(listOf(visual.left, visual.top, visual.width, visual.height).map { it / density }))
                .put("percent", JSONArray(listOf(box.left / width, box.top / height, box.width / width, box.height / height).map { (it * 100).roundToInt() }))
                .apply { element.contrast?.let { put("contrast", (it * 10).roundToInt() / 10.0) } }
        })).put("hints", JSONArray(hints()))

    private fun hints(): List<String> = buildList {
        val page = Rect(0f, 0f, width, height)
        for (element in elements) {
            val box = element.box
            val shown = box.intersect(page)
            if (box.width < 1f || box.height < 1f) add("${element.path} 大小为 0，看不见")
            else if (shown.width <= 0f || shown.height <= 0f) add("${element.path} 完全在屏幕外")
            else if (element.type !in DECORATION && (box.left < -1f || box.top < -1f || box.right > width + 1f || box.bottom > height + 1f))
                add("${element.path} 有一部分在屏幕外")
            if (element.truncated == true) add("${element.path} 的文字没显示全" + if (element.spec.optJSONObject("style")?.optBoolean("marquee") == true) "，会滚动" else "")
            if ((element.contrast ?: 21f) < LOW_CONTRAST) add("${element.path} 的文字和背景对比偏低（约 ${"%.1f".format(element.contrast)}）")
            if (element.type in BUTTONS && box.width > 1f && minOf(box.width, box.height) / density < 40f) add("${element.path} 视觉尺寸较小，请核对触摸热区")
        }
        for (first in elements.indices) for (second in first + 1 until elements.size) overlap(elements[first], elements[second])?.let(::add)
    }.take(40)

    private fun overlap(a: PreviewElement, b: PreviewElement): String? {
        if (a.type in DECORATION || b.type in DECORATION) return null
        if (a.path.startsWith(b.path + "/") || b.path.startsWith(a.path + "/")) return null
        // 播控行中间留的就是播放键的位置。
        if (setOf(a.type, b.type) == setOf("controls", "playPause")) return null
        if (a.spec.optString("relativeTo") == b.path.substringAfterLast('/') || b.spec.optString("relativeTo") == a.path.substringAfterLast('/')) {
            if ("artwork" in setOf(a.type, b.type)) return null
        }
        val common = a.box.intersect(b.box)
        if (common.width < 4f * density || common.height < 4f * density) return null
        val smaller = minOf(a.box.width * a.box.height, b.box.width * b.box.height)
        val share = common.width * common.height / smaller
        return if (share < .1f) null else "${a.path} 与 ${b.path} 重叠（占较小一方的 ${(share * 100).roundToInt()}%），有意叠放可忽略"
    }

    private companion object {
        val TEXTS = setOf("title", "artist", "text", "time")
        val DECORATION = setOf("shape", "image", "video", "group", "stack")
        val BUTTONS = setOf("favorite", "queue", "menu", "settings", "playPause", "previous", "next", "playMode")
        const val LOW_CONTRAST = 3f
    }
}

/** 从渲染好的界面读出每个元素的真实位置；元素由画布打的标记认出。 */
internal fun readPreview(owner: SemanticsOwner?, work: PreviewWork): PreviewReport {
    val layout = work.preset.layout(work.device.form)
    val found = ArrayList<PreviewElement>()
    fun visit(node: SemanticsNode, parent: String, siblings: JSONObject?) {
        val id = node.config.getOrNull(SemanticsProperties.TestTag)?.takeIf { it.startsWith(MSCS_ELEMENT_TAG) }?.removePrefix(MSCS_ELEMENT_TAG)
        if (id == null) { node.children.forEach { visit(it, parent, siblings) }; return }
        val spec = siblings?.let { findSpec(it, id) } ?: JSONObject().put("id", id)
        val path = if (parent.isEmpty()) id else "$parent/$id"
        // 队列列表的每一行都用同一组标记，只记第一行。
        if (found.none { it.path == path }) {
            val coordinates = node.layoutInfo.coordinates
            val box = if (coordinates.isAttached) coordinates.findRootCoordinates().localBoundingBoxOf(coordinates, clipBounds = false) else Rect.Zero
            val face = node.visualBounds()
            found += PreviewElement(path, spec, face ?: box, truncated = node.truncated(), layoutBox = box)
        }
        node.children.forEach { visit(it, path, spec) }
    }
    owner?.unmergedRootSemanticsNode?.let { visit(it, "", layout) }
    return PreviewReport(found, work.device.widthPx.toFloat(), work.device.heightPx.toFloat(), work.device.density,
        work.preset.runtime.program?.let {
            JSONObject().put("mode", if (it.logic) "logic" else "viewport").put("status", it.diagnostic)
                .put("event", it.lastEvent).put("warning", it.warning).put("dropped", it.dropped).put("stepMs", it.lastCostMs)
        }, work.preset.runtime.probe?.invoke())
}

/** stack 里的元素和外面同在一层，分组和队列模板各自一层。 */
private fun findSpec(owner: JSONObject, id: String): JSONObject? {
    val array = children(owner) ?: return null
    for (index in 0 until array.length()) {
        val element = array.optJSONObject(index) ?: continue
        if (element.optString("id") == id) return element
        if (element.optString("type") == "stack") findSpec(element, id)?.let { return it }
    }
    return null
}

/** 元素里的文字有没有被省略或裁掉；没有文字返回空。歌词本来就只露出一段，不算。 */
private fun SemanticsNode.truncated(): Boolean? {
    var result: Boolean? = null
    fun visit(node: SemanticsNode) {
        val layouts = ArrayList<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        layouts.firstOrNull()?.let { text ->
            val cut = text.hasVisualOverflow || (0 until text.lineCount).any(text::isLineEllipsized) || text.size.width > size.width + 1 ||
                node.boundsInRoot.width < node.size.width - 1
            result = result == true || cut
        }
        node.children.forEach(::visit)
    }
    visit(this)
    return result
}

/** 从画面上估文字与背景的对比度：占多数的颜色当背景，和它差得最远的一小撮当文字。 */
internal fun textContrast(bitmap: Bitmap, box: Rect): Float? {
    val left = box.left.roundToInt().coerceIn(0, bitmap.width)
    val top = box.top.roundToInt().coerceIn(0, bitmap.height)
    val width = box.right.roundToInt().coerceIn(0, bitmap.width) - left
    val height = box.bottom.roundToInt().coerceIn(0, bitmap.height) - top
    if (width < 8 || height < 8) return null
    val pixels = IntArray(width * height).also { bitmap.getPixels(it, 0, width, left, top, width, height) }
    val counts = HashMap<Int, Int>()
    // HashMap.merge 需要 API 24，minSdk 23 用普通写法计数。
    for (color in pixels) {
        val key = color and 0xF0F0F0
        counts[key] = (counts[key] ?: 0) + 1
    }
    val background = counts.maxBy { it.value }.key or 0x080808
    val ranked = counts.entries.map { mscsContrast(it.key or 0x080808, background) to it.value }.sortedByDescending { it.first }
    // 抗锯齿边缘和零星杂点不算，取排在最前面百分之二像素处的那档。
    var remaining = pixels.size / 50
    for ((contrast, count) in ranked) { remaining -= count; if (remaining <= 0) return contrast }
    return null
}

private fun SemanticsNode.visualBounds(): Rect? {
    for (child in children) {
        val tag = child.config.getOrNull(SemanticsProperties.TestTag)
        if (tag == "mscs-visual-bounds") {
            val coords = child.layoutInfo.coordinates
            if (coords.isAttached) return coords.findRootCoordinates().localBoundingBoxOf(coords, clipBounds = false)
        }
        if (tag?.startsWith(MSCS_ELEMENT_TAG) != true) child.visualBounds()?.let { return it }
    }
    return null
}

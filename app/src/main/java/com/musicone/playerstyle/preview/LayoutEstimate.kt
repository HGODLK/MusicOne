package com.musicone.playerstyle.preview

import android.content.Context
import androidx.compose.ui.geometry.Size
import com.musicone.playerstyle.MscsElementSpec
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.MscsSize
import com.musicone.playerstyle.mscsContentArea
import com.musicone.playerstyle.mscsElementRect
import com.musicone.playerstyle.mscsLayout
import com.musicone.playerstyle.mscsLayoutForms
import com.musicone.playerstyle.mscsScreenReference
import com.musicone.playerstyle.parseMscsLayout
import com.musicone.playerstyle.parseMscsSettings
import com.musicone.playerstyle.resolveMscsRects
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** 截不到画面时按布局规则算出最外层元素的位置；大小由内容决定的元素只给锚点，不猜宽高。 */
internal fun estimateLayout(context: Context, pack: MscsPackage, form: String): JSONObject {
    val device = previewDevice(context, form)
    val density = device.density
    val page = Size(device.widthPx.toFloat(), device.heightPx.toFloat())
    val area = device.insets.let { mscsContentArea(it.left.value * density, it.top.value * density, it.right.value * density,
        it.bottom.value * density, device.rotation, page) }
    val values = parseMscsSettings(pack.manifest).associate { it.key to it.defaultValue }
    val specs = mscsLayoutForms(form).firstNotNullOfOrNull { mscsLayout(pack, it) }?.let { parseMscsLayout(it, values).elements }.orEmpty()
    val known = specs.map { it.size(area.width, area.height, density) }
    val rects = resolveMscsRects(specs, known.map { (width, height) -> MscsSize(width ?: 0f, height ?: 0f) }, area.width, area.height, density)
    return JSONObject().put("estimated", true)
        .put("pageDp", JSONArray(listOf(device.width.roundToInt(), device.height.roundToInt())))
        .put("elements", JSONArray(specs.indices.map { index ->
            val spec = specs[index]
            // 以整块屏幕或挖孔为参照的元素不从内容区算起。
            val screen = mscsScreenReference(spec.relativeTo, device.cutout, device.rotation, page)
            val rect = if (screen != null && spec.flow == null) mscsElementRect(spec,
                MscsSize(known[index].first ?: 0f, known[index].second ?: 0f), screen, density)
                else rects[index].let { it.copy(left = it.left + area.left, top = it.top + area.top, right = it.right + area.left, bottom = it.bottom + area.top) }
            JSONObject().put("id", spec.id).put("type", spec.type)
                .put("dp", JSONArray(listOf(rect.left, rect.top, rect.width, rect.height).map { (it / density).roundToInt() }))
                .apply { if (spec.stack == null && (known[index].first == null || known[index].second == null)) put("sizeFromContent", true) }
        }))
}

private fun MscsElementSpec.size(width: Float, height: Float, density: Float): Pair<Float?, Float?> {
    val wide = widthFraction?.let { it * width } ?: widthDp?.let { it * density }
    val tall = heightFraction?.let { it * height } ?: heightDp?.let { it * density }
    val ratio = aspect ?: return wide to tall
    return (wide ?: tall?.let { it * ratio }) to (tall ?: wide?.let { it / ratio })
}

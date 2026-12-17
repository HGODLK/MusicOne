package com.musicone.playerstyle

import kotlin.math.roundToInt
import org.json.JSONObject

/** 固定宽高比的字段名，值是宽除以高；0 等于没写。 */
internal const val MSCS_ASPECT = "aspectRatio"
internal const val MSCS_MIN_ASPECT = 0.05
internal const val MSCS_MAX_ASPECT = 20.0
/** 文字的大小由内容和字号决定，固定比例没有意义。 */
private val ASPECT_UNUSED = setOf("title", "artist", "text")

/** 元素自己定下的大小，单位像素；为空的一边跟着内容走。 */
internal data class MscsOwnSize(val width: Int?, val height: Int?)

internal fun parseMscsAspect(element: JSONObject, values: Map<String, Any>): Float? =
    resolveMscsFloat(element.optionalValue(MSCS_ASPECT), values)?.takeIf { it > 0f }
        ?.coerceIn(MSCS_MIN_ASPECT.toFloat(), MSCS_MAX_ASPECT.toFloat())

internal fun normalizeMscsAspect(element: JSONObject, label: String, type: String, settings: Map<String, JSONObject>) {
    if (!hasMscsValue(element, MSCS_ASPECT)) return
    require(type !in ASPECT_UNUSED) { "$label.$MSCS_ASPECT 不能写在 $type 上：文字的大小由内容和字号决定" }
    (element.get(MSCS_ASPECT) as? Number)?.let { require(it.toDouble() >= 0.0) {
        "$label.$MSCS_ASPECT 是宽除以高，必须大于 0，例如正方形写 1、16:9 写 1.778；写 0 表示不固定比例" } }
    clampMscsLayoutNumber(element, MSCS_ASPECT, 0.0, MSCS_MAX_ASPECT, label, null, settings)
    (element.get(MSCS_ASPECT) as? Number)?.toDouble()?.takeIf { it > 0.0 && it < MSCS_MIN_ASPECT }
        ?.let { mscsClamped(label, MSCS_ASPECT, it, MSCS_MIN_ASPECT); element.put(MSCS_ASPECT, MSCS_MIN_ASPECT) }
}

/** 校验时这个元素是否固定了比例；绑定设置项的按固定处理。 */
internal fun JSONObject.keepsAspect() = hasMscsValue(this, MSCS_ASPECT) && (opt(MSCS_ASPECT) as? Number)?.toDouble() != 0.0

/**
 * 固定比例后的大小。只给一边时推出另一边，两边都给时在这个框里取最大，都不给时在可用范围 [mostWidth]×[mostHeight] 里取最大；
 * 碰到上限整体缩小，碰到下限整体放大，两者冲突时以下限为准。静止、拖动、stack 和分组都用它。
 */
internal fun mscsAspectSize(aspect: Float, width: Float?, height: Float?, limits: MscsLimits?, mostWidth: Float, mostHeight: Float,
    density: Float): MscsSize {
    val most = minOf(limits.width(mostWidth.coerceAtLeast(0f), density), limits.height(mostHeight.coerceAtLeast(0f), density) * aspect)
    val least = maxOf(limits.width(0f, density), limits.height(0f, density) * aspect)
    val wanted = listOfNotNull(width, height?.times(aspect)).minOrNull() ?: most
    val result = maxOf(minOf(wanted, most), least)
    return MscsSize(result, result / aspect)
}

/** 元素自己写明的大小，已套上下限和固定比例；[limitWidth]、[limitHeight] 是能用的最大范围。 */
internal fun mscsOwnSize(spec: MscsElementSpec, referenceWidth: Float, referenceHeight: Float, limitWidth: Int, limitHeight: Int,
    density: Float): MscsOwnSize {
    val width = mscsOwnWidth(spec, referenceWidth, limitWidth, density)
    val height = mscsOwnHeight(spec, referenceHeight, limitHeight, density)
    if (spec.aspect == null) return MscsOwnSize(width, height)
    val size = mscsAspectSize(spec.aspect, width?.toFloat(), height?.toFloat(), spec.limits, limitWidth.toFloat(), limitHeight.toFloat(), density)
    return MscsOwnSize(size.width.roundToInt(), size.height.roundToInt())
}

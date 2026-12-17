package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/** 自动排版容器的类型名；它只算位置，不画任何东西，子元素仍与外面的元素同在一层。 */
internal const val MSCS_STACK = "stack"
/** stack 套 stack 最多几层。 */
internal const val MSCS_MAX_STACK_DEPTH = 4
internal const val MSCS_MAX_GROW = 100.0
internal const val MSCS_MAX_STACK_GAP_DP = 500.0

internal val MSCS_STACK_DIRECTIONS = listOf("vertical", "horizontal")
internal val MSCS_STACK_ARRANGES = listOf("start", "center", "end", "spaceBetween", "spaceAround", "spaceEvenly")
internal val MSCS_STACK_ALIGNS = listOf("start", "center", "end", "stretch")
/** 写在任意元素上的尺寸上下限。 */
internal val MSCS_LIMIT_FIELDS = listOf("minWidthDp", "maxWidthDp", "minHeightDp", "maxHeightDp")
/** 写在 stack 自己身上的间距。 */
internal val MSCS_STACK_SPACES = listOf("gap", "padding", "paddingX", "paddingY")

internal enum class MscsArrange { START, CENTER, END, SPACE_BETWEEN, SPACE_AROUND, SPACE_EVENLY }
internal enum class MscsFlowAlign { START, CENTER, END, STRETCH }

/** stack 自己的排法。 */
internal data class MscsStackSpec(val horizontal: Boolean = false, val gapDp: Float = 0f, val paddingXDp: Float = 0f,
    val paddingYDp: Float = 0f, val arrange: MscsArrange = MscsArrange.START, val align: MscsFlowAlign = MscsFlowAlign.CENTER)

/** 元素在 stack 里的位置；[order] 是清单里的先后，宿主增删节点后仍按它排。 */
internal data class MscsFlowItem(val stack: String, val order: Int, val horizontal: Boolean, val grow: Float = 0f,
    val align: MscsFlowAlign = MscsFlowAlign.CENTER)

/** 尺寸上下限；两者冲突时以下限为准。 */
internal data class MscsLimits(val minWidthDp: Float? = null, val maxWidthDp: Float? = null,
    val minHeightDp: Float? = null, val maxHeightDp: Float? = null)

internal fun MscsLimits?.width(value: Float, density: Float): Float = limited(value, this?.minWidthDp, this?.maxWidthDp, density)
internal fun MscsLimits?.height(value: Float, density: Float): Float = limited(value, this?.minHeightDp, this?.maxHeightDp, density)

private fun limited(value: Float, min: Float?, max: Float?, density: Float): Float {
    val upper = if (max == null) value else minOf(value, max * density)
    return if (min == null) upper else maxOf(upper, min * density)
}

// 能按内容撑开的类型；其余类型自己没有大小，必须写明或用 grow，交叉方向不写时铺满。
private val MSCS_WIDE_CONTENT = setOf("title", "artist", "text", "quality", "audioInfo", "image", MSCS_STACK)
private val MSCS_TALL_CONTENT = MSCS_WIDE_CONTENT + setOf("time", "controls")
/** 交叉方向不写大小时铺满 stack；按钮不在其中，铺满会让点按范围大得离谱。 */
private val MSCS_CROSS_FILL = setOf("artwork", "lyrics", "queueList", "group", "shape", "clock", "progress", "volume", "time", "controls")

internal fun mscsFillsCross(type: String) = type in MSCS_CROSS_FILL

internal fun mscsContentSized(type: String, width: Boolean) = type in if (width) MSCS_WIDE_CONTENT else MSCS_TALL_CONTENT

/** 大小由所在的 stack 分给它。 */
internal fun MscsElementSpec.flowSized(width: Boolean): Boolean {
    val item = flow ?: return false
    if (item.horizontal == width) return item.grow > 0f
    return item.align == MscsFlowAlign.STRETCH || !mscsContentSized(type, width) && type in MSCS_CROSS_FILL
}

/** 宽度是否由布局定死，而不是跟着内容走。 */
internal val MscsElementSpec.sizedWidth get() = aspect != null || widthDp != null || widthFraction != null || flowSized(true)
internal val MscsElementSpec.sizedHeight get() = aspect != null || heightDp != null || heightFraction != null || flowSized(false)

internal fun parseMscsLimits(element: JSONObject, values: Map<String, Any>): MscsLimits? {
    fun number(key: String) = resolveMscsFloat(element.optionalValue(key), values)?.coerceIn(0f, MSCS_MAX_SIZE_DP.toFloat())
    return MscsLimits(number("minWidthDp"), number("maxWidthDp"), number("minHeightDp"), number("maxHeightDp"))
        .takeIf { it != MscsLimits() }
}

internal fun parseMscsStack(element: JSONObject, values: Map<String, Any>): MscsStackSpec {
    fun number(key: String) = resolveMscsFloat(element.optionalValue(key), values)
    val padding = number("padding") ?: 0f
    val limit = MSCS_MAX_STACK_GAP_DP.toFloat()
    return MscsStackSpec(mscsStackHorizontal(element), (number("gap") ?: 0f).coerceIn(-limit, limit),
        (number("paddingX") ?: padding).coerceIn(0f, limit), (number("paddingY") ?: padding).coerceIn(0f, limit),
        when (element.optionalTrimmedString("arrange")) {
            "center" -> MscsArrange.CENTER; "end" -> MscsArrange.END; "spaceBetween" -> MscsArrange.SPACE_BETWEEN
            "spaceAround" -> MscsArrange.SPACE_AROUND; "spaceEvenly" -> MscsArrange.SPACE_EVENLY; else -> MscsArrange.START },
        parseMscsFlowAlign(element.optionalTrimmedString("align")) ?: MscsFlowAlign.CENTER)
}

internal fun mscsStackHorizontal(element: JSONObject) = element.optionalTrimmedString("direction") == "horizontal"

private fun parseMscsFlowAlign(raw: String?) = when (raw) {
    "start" -> MscsFlowAlign.START; "center" -> MscsFlowAlign.CENTER; "end" -> MscsFlowAlign.END
    "stretch" -> MscsFlowAlign.STRETCH; else -> null
}

/** 子元素所在 stack 的信息，解析子元素时用。 */
internal class MscsStackOwner(val id: String, val spec: MscsStackSpec)

internal fun parseMscsFlowItem(element: JSONObject, values: Map<String, Any>, owner: MscsStackOwner, order: Int) =
    MscsFlowItem(owner.id, order, owner.spec.horizontal,
        (resolveMscsFloat(element.optionalValue("grow"), values) ?: 0f).coerceIn(0f, MSCS_MAX_GROW.toFloat()),
        parseMscsFlowAlign(element.optionalTrimmedString("alignSelf")) ?: owner.spec.align)

/** 把 stack 里的元素摊平到同一层：先是 stack 自己，再是它的子元素，与清单里的先后一致。 */
internal fun mscsFlattenStacks(elements: JSONArray, owner: String? = null): List<Pair<JSONObject, String?>> = buildList {
    for (index in 0 until elements.length()) {
        val element = elements.optJSONObject(index) ?: continue
        add(element to owner)
        if (element.optString("type") == MSCS_STACK) element.optJSONArray("elements")?.let { addAll(mscsFlattenStacks(it, element.optString("id"))) }
    }
}

/** 此刻要显示的元素；stack 藏起来时，里面的一起藏，其余元素补上空出的位置。 */
internal fun mscsVisibleSpecs(elements: List<MscsElementSpec>, values: Map<String, Any>, active: Set<String>?): List<MscsElementSpec> {
    val hidden = HashSet<String>()
    return elements.filter { spec ->
        val shown = spec.visible && mscsVisible(spec.visibleWhen, values, active) && spec.flow?.stack !in hidden
        if (!shown && spec.stack != null) hidden += spec.id
        shown
    }
}

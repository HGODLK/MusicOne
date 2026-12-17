package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/** stack 只排位置，写了这些也不会有任何效果，直接说清楚该写在哪。 */
private val STACK_UNUSED = listOf("style", "opacity", "blur", "blurRadius", "blurDp", "rotate", "scale", "scaleX", "scaleY", "pivot",
    "asset", "text", "shape", "fit", "animate", "bind", "wordBind", "drag", "fixedOrientation", "item") + MscsGesture.entries.map { it.field }

/** 外层 stack 的方向、对齐，以及它在两个方向上的大小是否已经定死。 */
private class StackParent(val row: Boolean, val align: String, val sizedWidth: Boolean, val sizedHeight: Boolean)

/** 尺寸上下限与 stack 自己的数值，基础写法和状态覆盖都走这里。 */
internal fun normalizeMscsFlowFields(element: JSONObject, label: String, type: String, settings: Map<String, JSONObject>, partial: Boolean) {
    for (key in MSCS_LIMIT_FIELDS) clampMscsLayoutNumber(element, key, 0.0, MSCS_MAX_SIZE_DP, label, null, settings)
    for ((min, max) in listOf("minWidthDp" to "maxWidthDp", "minHeightDp" to "maxHeightDp")) {
        val low = (element.opt(min) as? Number)?.toDouble() ?: continue
        val high = (element.opt(max) as? Number)?.toDouble() ?: continue
        mscsGuard { require(low <= high) { "$label.$min 不能大于 $max" } }
    }
    mscsGuard { normalizeMscsAspect(element, label, type, settings) }
    if (hasMscsValue(element, "grow")) mscsGuard {
        (element.get("grow") as? Number)?.let { require(it.toDouble() > 0.0) { "$label.grow 必须大于 0；不分剩余空间就不要写" } }
        clampMscsLayoutNumber(element, "grow", 0.0, MSCS_MAX_GROW, label, null, settings)
    }
    choice(element, "alignSelf", MSCS_STACK_ALIGNS, label)
    if (type != MSCS_STACK) return
    mscsGuard { STACK_UNUSED.firstOrNull { hasMscsValue(element, it) }?.let { key ->
        throw IllegalArgumentException("$label 是 stack，只排位置不画东西，不能写 $key；写在里面的元素上，底板用 shape 加 relativeTo 挂到它上面") } }
    mscsGuard { if (partial) require(!hasMscsValue(element, "direction")) { "$label 不能覆盖 direction；两种方向各写一个 stack，用 visibleWhen 切换" } }
    val limit = MSCS_MAX_STACK_GAP_DP
    clampMscsLayoutNumber(element, "gap", -limit, limit, label, null, settings)
    for (key in listOf("padding", "paddingX", "paddingY")) clampMscsLayoutNumber(element, key, 0.0, limit, label, null, settings)
    choice(element, "direction", MSCS_STACK_DIRECTIONS, label)
    choice(element, "arrange", MSCS_STACK_ARRANGES, label)
    choice(element, "align", MSCS_STACK_ALIGNS, label)
}

/** 逐个校验 stack 的子元素；嵌套的 stack 由 normalizeMscsElement 再走到这里。 */
internal fun validateMscsStackChildren(stack: JSONObject, label: String, scope: MscsExtendedScope) {
    val children = stack.opt("elements")
    require(children is JSONArray && children.length() > 0) { "$label.elements 必须是非空数组" }
    for (index in 0 until children.length()) {
        val child = children.opt(index)
        val name = "$label.elements[$index]"
        mscsGuard {
            require(child is JSONObject) { "$name 必须是对象" }
            mscsGuard { require(!hasMscsValue(child, "relativeTo")) { "$name 在 stack 里，位置由 stack 决定，不能写 relativeTo" } }
            normalizeMscsElement(child, name, scope.settings, scope)
        }
    }
}

/** 一层元素里所有 stack 的整体规则：层数、子元素的大小写法。[grouped] 表示这一层在分组里。 */
internal fun checkMscsStacks(elements: JSONArray, label: String, grouped: Boolean) {
    for (index in 0 until elements.length()) {
        val element = elements.getJSONObject(index)
        if (element.optString("type") == MSCS_STACK) mscsGuard { checkStack(element, "$label.elements[$index]", null, 1, grouped) }
    }
}

private fun JSONObject.writes(width: Boolean) = if (width) hasMscsValue(this, "width") || hasMscsValue(this, "widthDp")
    else hasMscsValue(this, "height") || hasMscsValue(this, "heightDp")

private fun checkStack(stack: JSONObject, label: String, parent: StackParent?, depth: Int, grouped: Boolean) {
    require(depth <= MSCS_MAX_STACK_DEPTH) { "$label stack 最多嵌套 $MSCS_MAX_STACK_DEPTH 层" }
    val row = mscsStackHorizontal(stack)
    fun sized(width: Boolean): Boolean = stack.keepsAspect() || stack.writes(width) || hasMscsValue(stack, if (width) "minWidthDp" else "minHeightDp") ||
        parent != null && if (parent.row == width) hasMscsValue(stack, "grow")
            else stack.optString("alignSelf", parent.align) == "stretch" && (if (width) parent.sizedWidth else parent.sizedHeight)
    val own = StackParent(row, stack.optString("align", "center"), sized(true), sized(false))
    val definite = if (row) own.sizedWidth else own.sizedHeight
    val main = if (row) "width" else "height"
    val children = stack.getJSONArray("elements")
    for (index in 0 until children.length()) {
        val child = children.getJSONObject(index)
        val name = "$label.elements[$index]"
        val type = child.getString("type")
        val writings = mutableListOf(name to child)
        child.optJSONObject("states")?.let { states -> states.keys().forEach { writings += "$name.states.$it" to states.getJSONObject(it) } }
        for ((place, owner) in writings) mscsGuard {
            for (key in listOf("x", "y")) require(!hasMscsValue(owner, key) || (owner.opt(key) as? Number)?.toDouble() == 0.0) {
                "$place 在 stack 里，位置由 stack 决定，不能写 $key；微调请用 dx、dy" }
            val grows = hasMscsValue(owner, "grow")
            require(!grows || !owner.writes(row)) { "$place 不能同时写 grow 和 $main／${main}Dp：grow 是分剩余空间，两者选一个" }
            require(definite || !grows) { "$place 不能用 grow：外面的 stack 没写 $main／${main}Dp，按内容撑开时没有剩余空间可分" }
            require(definite || !hasMscsValue(owner, main)) { "$place 不能用比例 $main：外面的 stack 没写 $main／${main}Dp，改用 ${main}Dp" }
        }
        val aspect = child.keepsAspect()
        mscsGuard { require(hasMscsValue(child, "grow") || child.writes(row) || mscsContentSized(type, row) || aspect) {
            "$name（$type）没有自己的大小，要写 $main／${main}Dp、grow 或 $MSCS_ASPECT" } }
        val cross = if (row) "height" else "width"
        mscsGuard { require(aspect || child.writes(!row) || mscsContentSized(type, !row) || mscsFillsCross(type) ||
            child.optString("alignSelf", own.align) == "stretch") { "$name（$type）没有自己的大小，要写 $cross／${cross}Dp" } }
        // 分组里的播放键由宿主提到整页参加飞行，离开 stack 就排不进去了。
        mscsGuard { require(!grouped || type != "playPause" && type != "controls" && !child.onlyPlays()) {
            "$name 分组里的 stack 不能放播放键；把 stack 放到布局最外层，底板用 shape 加 relativeTo 挂到它上面" } }
        if (type == MSCS_STACK) checkStack(child, name, own, depth + 1, grouped)
    }
}

private fun JSONObject.onlyPlays(): Boolean {
    if (optString("type") != "image") return false
    val tap = opt("tap")
    return tap == "playPause" || tap is JSONArray && tap.length() == 1 && tap.opt(0) == "playPause"
}

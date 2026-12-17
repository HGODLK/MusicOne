package com.musicone.playerstyle

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** 分配剩余空间的一项：权重与上下限，单位像素。 */
internal data class MscsGrowItem(val weight: Float, val min: Float, val max: Float)

/** 按权重分配；有的项碰到上下限时先定下来，剩下的再按权重分，直到没有人越界。空间为负时各取下限。 */
internal fun mscsDistribute(free: Float, items: List<MscsGrowItem>): List<Float> {
    val result = FloatArray(items.size)
    val open = items.indices.toMutableList()
    var left = free
    while (open.isNotEmpty()) {
        val total = open.sumOf { items[it].weight.toDouble() }.toFloat()
        val wanted = open.associateWith { if (left <= 0f || total <= 0f) 0f else left * items[it].weight / total }
        val given = wanted.mapValues { (index, value) -> maxOf(minOf(value, items[index].max), items[index].min) }
        val excess = open.sumOf { (given.getValue(it) - wanted.getValue(it)).toDouble() }
        // 总体被下限撑大时先定触到下限的，被上限压小时先定触到上限的，与网页弹性布局的规则相同。
        val settled = when {
            excess > .01 -> open.filter { given.getValue(it) > wanted.getValue(it) }
            excess < -.01 -> open.filter { given.getValue(it) < wanted.getValue(it) }
            else -> open.toList()
        }
        settled.forEach { result[it] = given.getValue(it); left -= result[it] }
        open.removeAll(settled)
    }
    return result.toList()
}

/**
 * stack 的尺寸与位置计算。静止布局、拖动两端、分组跟手和单测都走这一份，同样的输入必然得到同样的位置。
 * [specs] 与画布节点一一对应，为空表示这一端没有它；[natural] 给出元素按内容撑开的大小，参数是可用的最大宽高，
 * 已经定死的一边最小值与最大值相等。
 */
internal class MscsStackLayout(private val specs: List<MscsElementSpec?>, private val density: Float,
    private val natural: (index: Int, width: Float, height: Float) -> MscsSize) {
    private val children: Map<String, List<Int>> = specs.indices.filter { specs[it]?.flow != null }
        .groupBy { specs[it]!!.flow!!.stack }.mapValues { (_, list) -> list.sortedBy { specs[it]!!.flow!!.order } }
    private val sizes = arrayOfNulls<MscsSize>(specs.size)
    private val slots = arrayOfNulls<MscsRect>(specs.size)
    private val contents = HashMap<String, MscsRect>()
    private var limitWidth = 0f
    private var limitHeight = 0f

    /** 排好以后元素的槽位；不归 stack 管或这一端不存在时为空。 */
    fun slot(index: Int): MscsRect? = slots[index]

    fun has(index: Int): Boolean = specs[index] != null

    /** stack 扣掉内边距后的区域。 */
    fun content(stack: String): MscsRect? = contents[stack]

    /** 从最外层的 stack 开始排；它自己像普通元素一样按锚点放在 [reference] 里。 */
    fun solve(root: Int, reference: MscsRect, limitWidth: Float, limitHeight: Float): MscsRect {
        this.limitWidth = limitWidth
        this.limitHeight = limitHeight
        val spec = requireNotNull(specs[root])
        val size = measure(root, reference.width, reference.height, null, null, limitWidth, limitHeight)
        return mscsElementRect(spec, size, reference, density).also { place(root, it) }
    }

    private fun written(spec: MscsElementSpec, width: Boolean, reference: Float): Float? =
        if (width) mscsOwnWidth(spec, reference, limitWidth.roundToInt(), density)?.toFloat()
        else mscsOwnHeight(spec, reference, limitHeight.roundToInt(), density)?.toFloat()

    /** given 是 stack 分给它的大小，优先于自己写的；room 是没写大小时最多能撑到多大。 */
    private fun measure(index: Int, referenceWidth: Float, referenceHeight: Float, givenWidth: Float?, givenHeight: Float?,
        roomWidth: Float, roomHeight: Float): MscsSize {
        val spec = requireNotNull(specs[index])
        val writtenWidth = givenWidth ?: written(spec, true, referenceWidth)
        val writtenHeight = givenHeight ?: written(spec, false, referenceHeight)
        val kept = spec.aspect?.let { mscsAspectSize(it, writtenWidth, writtenHeight, spec.limits, roomWidth, roomHeight, density) }
        val width = if (kept == null) writtenWidth else kept.width.roundToInt().toFloat()
        val height = if (kept == null) writtenHeight else kept.height.roundToInt().toFloat()
        // 按内容撑开的一律向上取整：少半个像素文字就会被截断。
        fun fit(size: MscsSize) = MscsSize(width ?: ceil(spec.limits.width(size.width, density) - .001f),
            height ?: ceil(spec.limits.height(size.height, density) - .001f))
        val mostWidth = width ?: spec.limits.width(roomWidth.coerceAtLeast(0f), density)
        val mostHeight = height ?: spec.limits.height(roomHeight.coerceAtLeast(0f), density)
        val size = if (spec.stack != null) {
            val hug = arrange(index, width, height, mostWidth, mostHeight)
            // 上下限改变了它的大小时，按定下来的大小重新分一次。
            fit(hug).also { if (abs(it.width - hug.width) >= 1f || abs(it.height - hug.height) >= 1f)
                arrange(index, it.width, it.height, it.width, it.height) }
        } else if (width != null && height != null) MscsSize(width, height)
        else fit(natural(index, mostWidth, mostHeight))
        sizes[index] = size
        return size
    }

    /** 给 stack 的子元素定大小，返回内容撑开的大小（含内边距）。 */
    private fun arrange(index: Int, width: Float?, height: Float?, mostWidth: Float, mostHeight: Float): MscsSize {
        val spec = requireNotNull(specs[index])
        val stack = requireNotNull(spec.stack)
        val row = stack.horizontal
        val items = children[spec.id].orEmpty()
        val padWidth = stack.paddingXDp * 2f * density
        val padHeight = stack.paddingYDp * 2f * density
        fun inner(value: Float, pad: Float) = (value - pad).coerceAtLeast(0f)
        val main = if (row) width?.let { inner(it, padWidth) } else height?.let { inner(it, padHeight) }
        val cross = if (row) height?.let { inner(it, padHeight) } else width?.let { inner(it, padWidth) }
        val roomMain = main ?: if (row) inner(mostWidth, padWidth) else inner(mostHeight, padHeight)
        val roomCross = cross ?: if (row) inner(mostHeight, padHeight) else inner(mostWidth, padWidth)
        val gaps = stack.gapDp * density * (items.size - 1).coerceAtLeast(0)
        fun MscsSize.main() = if (row) this.width else this.height
        fun MscsSize.cross() = if (row) this.height else this.width
        fun explicit(item: Int, isMain: Boolean): Boolean = specs[item]!!.let {
            if (isMain == row) it.widthDp != null || it.widthFraction != null else it.heightDp != null || it.heightFraction != null }
        fun grows(item: Int) = specs[item]!!.flow!!.grow > 0f
        fun aspect(item: Int) = specs[item]!!.aspect != null
        // 自己没写交叉方向的大小、要跟着 stack 走的元素；固定比例又写了排列方向大小的，由比例推出来。
        fun fills(item: Int) = !explicit(item, false) && specs[item]!!.flowSized(!row) &&
            !(aspect(item) && (explicit(item, true) || grows(item) && cross == null))
        var used = gaps
        var widest = 0f
        fun run(item: Int, givenMain: Float?, crossNow: Float) {
            val limits = specs[item]!!.limits
            val givenCross = if (!fills(item)) null
                else (if (row) limits.height(crossNow, density) else limits.width(crossNow, density)).roundToInt().toFloat()
            val room = (roomMain - used).coerceAtLeast(0f)
            val size = if (row) measure(item, roomMain, roomCross, givenMain, givenCross, room, roomCross)
                else measure(item, roomCross, roomMain, givenCross, givenMain, roomCross, room)
            used += size.main()
            widest = maxOf(widest, size.cross())
        }
        val fixed = items.filterNot(::grows)
        // 大小写死的先占位置，按内容撑开的再用剩下的，靠比例推出来的最后在余下的空间里取最大；要铺满交叉方向的等宽度定下来再量。
        val order = fixed.sortedBy { if (explicit(it, true)) 0 else if (aspect(it)) 2 else 1 }
        order.filter { cross != null || !fills(it) }.forEach { run(it, null, cross ?: 0f) }
        val known = cross ?: widest.takeIf { it > 0f } ?: roomCross
        if (cross == null) order.filter(::fills).forEach { run(it, null, known) }
        val growing = items.filter(::grows)
        val free = if (main == null) 0f else main - used
        val shares = mscsDistribute(free, growing.map { item ->
            val limits = specs[item]!!.limits
            fun edge(value: Float) = if (row) limits.width(value, density) else limits.height(value, density)
            MscsGrowItem(specs[item]!!.flow!!.grow, edge(0f), edge(Float.MAX_VALUE))
        })
        growing.forEachIndexed { position, item -> run(item, shares[position].roundToInt().toFloat(), known) }
        val hugWidth = (if (row) used else widest) + padWidth
        val hugHeight = (if (row) widest else used) + padHeight
        return MscsSize(width ?: hugWidth.coerceAtLeast(0f), height ?: hugHeight.coerceAtLeast(0f))
    }

    /** 大小都定好以后从外往里放。放不下时按起点排，多出来的越过末端，不压缩写死的尺寸。 */
    private fun place(index: Int, rect: MscsRect) {
        slots[index] = rect
        val spec = requireNotNull(specs[index])
        val stack = spec.stack ?: return
        val row = stack.horizontal
        val area = MscsRect(rect.left + stack.paddingXDp * density, rect.top + stack.paddingYDp * density,
            rect.right - stack.paddingXDp * density, rect.bottom - stack.paddingYDp * density)
        contents[spec.id] = area
        val items = children[spec.id].orEmpty()
        if (items.isEmpty()) return
        val gap = stack.gapDp * density
        fun size(item: Int) = requireNotNull(sizes[item])
        val total = items.sumOf { (if (row) size(it).width else size(it).height).toDouble() }.toFloat() + gap * (items.size - 1)
        val free = (if (row) area.width else area.height) - total
        val spread = free.coerceAtLeast(0f)
        val (lead, between) = when (stack.arrange) {
            MscsArrange.START -> 0f to 0f
            MscsArrange.CENTER -> free / 2f to 0f
            MscsArrange.END -> free to 0f
            MscsArrange.SPACE_BETWEEN -> 0f to if (items.size > 1) spread / (items.size - 1) else 0f
            MscsArrange.SPACE_AROUND -> spread / items.size / 2f to spread / items.size
            MscsArrange.SPACE_EVENLY -> spread / (items.size + 1) to spread / (items.size + 1)
        }
        var at = (if (row) area.left else area.top) + lead
        for (item in items) {
            val child = requireNotNull(specs[item])
            val own = size(item)
            val side = when (child.flow!!.align) { MscsFlowAlign.CENTER -> .5f; MscsFlowAlign.END -> 1f; else -> 0f }
            val left = (if (row) at else area.left + (area.width - own.width) * side) + child.dxDp * density
            val top = (if (row) area.top + (area.height - own.height) * side else at) + child.dyDp * density
            place(item, MscsRect(left, top, left + own.width, top + own.height))
            at += (if (row) own.width else own.height) + gap + between
        }
    }
}

/** 一层里没有 stack 时返回空，调用方完全走原来的算法。 */
internal fun mscsStackLayout(specs: List<MscsElementSpec?>, density: Float,
    natural: (Int, Float, Float) -> MscsSize): MscsStackLayout? =
    if (specs.none { it?.stack != null }) null else MscsStackLayout(specs, density, natural)

/** 拖动两端里的一端；没有预览的元素两端相同，这一端不存在时为空。 */
internal fun MscsElementSpec.endpoint(open: Boolean): MscsElementSpec? {
    val preview = extras?.preview ?: return this
    return if (open) preview.on else preview.off
}

/** 元素自己写明的宽度，已套上下限；没写时为空。 */
internal fun mscsOwnWidth(spec: MscsElementSpec, reference: Float, limit: Int, density: Float): Int? =
    mscsTargetDimensionPx(spec.widthDp, spec.widthFraction, reference, limit, density)
        ?.let { if (spec.limits == null) it else spec.limits.width(it.toFloat(), density).roundToInt() }

internal fun mscsOwnHeight(spec: MscsElementSpec, reference: Float, limit: Int, density: Float): Int? =
    mscsTargetDimensionPx(spec.heightDp, spec.heightFraction, reference, limit, density)
        ?.let { if (spec.limits == null) it else spec.limits.height(it.toFloat(), density).roundToInt() }

package com.musicone.stats

import kotlin.math.*
import java.time.YearMonth

private data class Cell(val col: Int, val row: Int, val x: Float, val y: Float, val idx: Int)
private class Branch(val cells: List<Cell>, val x: Float, val y: Float, val at: Float) {
    val children = mutableListOf<Branch>()
}

internal class DotField(val slide: Slide, year: Int) {
    private val sources = slide.scene == Scene.SHARE
    private val annual = slide.values.size > 31 && !sources
    private val cols = if (sources) 10 else if (annual) 25 else 7
    private val step = (if (sources) 231f else 300f) / cols
    private val rows = (slide.offset+slide.values.size+cols-1)/cols
    private val cellRadius = (step-2)*.435f
    private val cells = slide.values.indices.map {
        val col = (it+slide.offset)%cols
        val row = (it+slide.offset)/cols
        Cell(col,row,(col-(cols-1)/2f)*step,(row-(rows-1)/2f)*step,it)
    }
    private val order = cells.sortedWith(compareBy<Cell> { it.x }.thenBy { it.y })
    private val groups = if (annual) {
        var offset = 0
        (1..12).map { month ->
            val count = YearMonth.of(year,month).lengthOfMonth()
            order.drop(offset).take(count).sortedBy { it.y }.also { offset += count }
        }
    } else order.map { listOf(it) }
    private val times = when {
        sources -> listOf(0,140,275,405,618)
        annual -> listOf(0,195,356,509,636,1000)
        else -> listOf(0,179,340,716)
    }
    private val spreads = when {
        sources -> listOf(.67f,.86f,.96f,1f)
        annual -> listOf(.57f,.79f,.91f,.97f,1f)
        else -> listOf(.62f,.85f,1f)
    }
    private fun List<Cell>.cx() = sumOf { it.x.toDouble() }.toFloat()/size
    private fun List<Cell>.cy() = sumOf { it.y.toDouble() }.toFloat()/size
    private val root = Branch(cells,cells.cx(),cells.cy(),0f)
    init { split(root,0) }
    private fun split(parent: Branch,k: Int) {
        if (k >= spreads.size) return
        val group = parent.cells
        val mx = (group.minOf { it.col }+group.maxOf { it.col })/2
        val my = (group.minOf { it.row }+group.maxOf { it.row })/2
        val delay = 36*(hypot(parent.x-root.x,parent.y-root.y)/(step*cols*.48f)).unit()
        group.groupBy {
            when {
                k == spreads.lastIndex -> it.idx
                k == 3 -> it.col
                else -> (if (it.col > mx) 1 else 0) + (if (it.row > my) 2 else 0)
            }
        }.values.forEach {
            val node = Branch(it,mix(root.x,it.cx(),spreads[k]),mix(root.y,it.cy(),spreads[k]),times[k]+delay)
            parent.children.add(node)
            split(node,k+1)
        }
    }

    /** 日历铺好后的各个圆点，按列排序；新年数字散开时逐点对应。 */
    fun spots(tone: Int, pale: Int) = order.map { Spot(it.x, it.y, cellRadius, if (slide.values[it.idx] == 0L) pale else tone) }

    // 每层继承父节点仍在进行的位移，分裂时不重新起步。
    fun seed(ink: StoryInk, q: Float, tone: Int) = with(ink) {
        val ms = q*times.last()
        val travel = glide(ms/415)
        val color = if (sources) tone else blend(fg,tone,smooth(q/.77f))
        val size = if (sources) mix(ink.radius,cellRadius*.78f,smooth(ms/210))
            else mix(ink.radius,max(ink.radius,min(step*.79f,16f*dp)),smooth(ms/245))
        val r = mix(size,cellRadius,smooth((ms-170)/(times.last()-170)))
        val muted = blend(color,pale,smooth((q-.7f)/.3f))
        fun draw(node: Branch,x: Float,y: Float) {
            if (node.children.isEmpty() || ms <= node.children.first().at) {
                dot(x,y,r,if (slide.values[node.cells.first().idx]==0L) muted else color)
            } else for (child in node.children) {
                val f = glide((ms-child.at)/min(if (sources) 260f else 425f,times.last()-child.at))
                draw(child,x+(child.x-node.x)*f,y+(child.y-node.y)*f)
            }
        }
        draw(root,mix(if (sources) 0f else x0,root.x,travel),mix(if (sources) 0f else y0,root.y,travel))
    }

    fun share(ink: StoryInk, target: Slide,t: Float,tone: Int,ends: Boolean) = with(ink) {
        for (cell in cells) {
            val i = cell.idx
            val lag = .13f*hypot(cell.col-4.5f,cell.row-4.5f)/6.4f
            val u = glide((t-lag)/(1-lag))
            val start = if (slide.values[i]==0L) pale else tone
            if (ends) {
                val f = 1-t
                val outer = glide(f/.82f)
                val inner = glide((f-.21f-lag)/(.79f-lag))
                dot((cell.col/5-.5f)*5*step*outer+(cell.col%5-2)*step*inner,
                    (cell.row/5-.5f)*5*step*outer+(cell.row%5-2)*step*inner,cellRadius*glide(f/.62f),start)
            } else dot(cell.x,cell.y,cellRadius,blend(start,if (target.values[i]==0L) pale else tone,u))
        }
    }

    fun bars(ink: StoryInk,b: Slide,q: Float,tone: Int,cover: Float = 0f,old: Int = b.selected,change: Float = 1f) = with(ink) {
        val n = b.values.size
        val spacing = 300f/n
        val maxValue = b.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val rad = (spacing-3)*.39f
        val fade = 1-smooth((cover-.54f)/.42f)
        val gray = blend(fg,bg,.62f)
        if (cover > 0) {
            c.save()
            clip(0f,0f,264*(1+.6f*(1-glide(cover/.6f))),.24f)
        }
        b.values.forEachIndexed { i,value ->
            val lag = .11f*i/n
            val f = glide((q-lag)/(1-lag))
            val x = (i-(n-1)*.5f)*spacing
            val h = max(2f,value*195f/maxValue)
            val top = 97.5f-h+min(rad,h/2)
            val end = 97.5f-min(rad,h/2)
            val color = blend(if (i==old) tone else gray, if (i==b.selected) tone else gray,change)
            val group = groups.getOrNull(i).orEmpty()
            if (f < .96f) group.forEachIndexed { j,cell ->
                dot(mix(cell.x,x,smooth(f/.83f)),mix(cell.y,mix(top,end,(j+.5f)/group.size),smooth((f-.13f)/.87f)),
                    mix(cellRadius,rad,f),blend(if (slide.values[cell.idx]==0L) pale else tone,color,f),1-smooth((f-.58f)/.38f))
            }
            val join = smooth((f-.24f)/.68f)
            val u = glide((cover-.09f*i/n)/.89f)
            val cx = mix(x,(i-(n-1)*.5f)*264/n,u)
            line(cx,mix(end,132f,u),cx,mix(mix(end,top,join),-132f,u),mix(rad,264f/n*.51f,u),blend(color,tone,u),join*fade)
            if (annual || i%7==0) text((i+1).toString(),x,116f,11f,fg,smooth((q-.55f)/.45f)*(1-smooth(cover/.35f)),24f)
        }
        if (cover > 0) c.restore()
    }
}

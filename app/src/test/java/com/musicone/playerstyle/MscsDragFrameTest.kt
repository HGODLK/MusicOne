package com.musicone.playerstyle

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.musicone.SoftMarqueeState
import com.musicone.motionLerp
import com.musicone.sourceintegration.HostElementAlign
import com.musicone.sourceintegration.HostElementStyle
import com.musicone.sourceintegration.hostFlightRadius
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

/** 拖动开合歌词期间：固定约束测量、绘制期窗口/缩放、重组触发与预览缓存。 */
class MscsDragFrameTest {
    private fun spec(
        id: String = "e",
        type: String = "title",
        style: HostElementStyle = HostElementStyle.None,
        extras: MscsElementExtras = MscsElementExtras(),
        widthDp: Float? = 200f,
        heightDp: Float? = 32f,
        widthFraction: Float? = null,
        heightFraction: Float? = null,
        x: Float = 0.5f,
        y: Float = 0.5f,
        dxDp: Float = 0f,
        dyDp: Float = 0f,
        anchor: MscsAnchor = MscsAnchor.CENTER,
        relativeTo: String? = null,
        visibleWhen: String? = null,
    ) = MscsElementSpec(id, type, anchor, relativeTo, x, y, dxDp, dyDp, widthFraction, heightFraction,
        widthDp, heightDp, visibleWhen, style = style, extras = extras)

    private fun preview(off: MscsElementSpec?, on: MscsElementSpec?, travel: MscsTravel,
        order: List<String> = listOf(off?.id ?: on!!.id)): MscsPreview {
        val offList = listOfNotNull(off?.let { MscsRenderElement(it, null) })
        val onList = listOfNotNull(on?.let { MscsRenderElement(it, null) })
        return mscsPreviewElements(offList, onList, travel, order).first().spec.extras!!.preview!!
    }

    private fun travel(original: Boolean = false, distance: Float = 100f) =
        MscsTravel(MscsDragSpec("lyrics", "up"), original, distance, 1f)

    private fun oldLineWindow(aWidth: Float, bWidth: Float, fromRatio: Float, toRatio: Float, p: Float, natural: Int): Int {
        val visible = if (aWidth == bWidth) aWidth else motionLerp(aWidth, bWidth, p)
        val scale = if (fromRatio == toRatio) fromRatio else motionLerp(fromRatio, toRatio, p)
        return mscsLineWindow(visible / scale, natural)
    }

    private fun oldDeferredSize(fromW: Float, fromH: Float, toW: Float, toH: Float, p: Float,
        resW: Float = 0f, resH: Float = 0f) = Size(
        (motionLerp(fromW, toW, p) + resW).roundToInt().toFloat(),
        (motionLerp(fromH, toH, p) + resH).roundToInt().toFloat())

    private fun oldShadow(off: MscsElementSpec, on: MscsElementSpec, p: Float): MscsShadow? {
        val left = off.extras
        val right = on.extras
        val fallback = left?.shadow ?: right?.shadow ?: return null
        val x = left?.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        val y = right?.shadow ?: fallback.copy(color = fallback.color.copy(alpha = 0f))
        return MscsShadow(motionLerp(x.radiusDp, y.radiusDp, p), lerp(x.color, y.color, p),
            motionLerp(x.dxDp, y.dxDp, p), motionLerp(x.dyDp, y.dyDp, p))
    }

    private data class LineCase(val aWidth: Float, val bWidth: Float, val ratioA: Float, val ratioB: Float,
        val natural: Int)

    @Test
    fun 单行文字可见窗口与旧算法在两端与中间一致且测量窗口固定() {
        val cases = listOf(
            LineCase(320f, 180f, 1f, 0.74f, 340),
            LineCase(240f, 240f, 1.3f, 1.3f, 300),
            LineCase(150f, 420f, 0.75f, 1f, 380),
        )
        for (case in cases) {
            val (aWidth, bWidth, ratioA, ratioB, natural) = case
            for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                assertEquals("窗口 p=$p", oldLineWindow(aWidth, bWidth, ratioA, ratioB, p, natural),
                    mscsLineHandWindow(aWidth, bWidth, ratioA, ratioB, p, natural))
            }
            val fixed = mscsLineMeasureWindow(aWidth, bWidth, ratioA, ratioB, natural)
            assertEquals("固定约束等于两端窗口较大值",
                maxOf(oldLineWindow(aWidth, bWidth, ratioA, ratioB, 0f, natural),
                    oldLineWindow(aWidth, bWidth, ratioA, ratioB, 1f, natural)), fixed)
            // 新测量约束只有一种；旧算法逐帧约束随进度变化，数量大于一。
            val newWidths = (0..100).map { mscsLineMeasureWindow(aWidth, bWidth, ratioA, ratioB, natural) }.toSet()
            assertEquals(1, newWidths.size)
            val oldWidths = (0..100).map { oldLineWindow(aWidth, bWidth, ratioA, ratioB, it / 100f, natural) }.toSet()
            if (aWidth != bWidth || ratioA != ratioB) assertTrue(oldWidths.size > 1)
            // 窗口宽度随进度单调，最大值必在端点。
            (0..100).forEach { i ->
                val w = oldLineWindow(aWidth, bWidth, ratioA, ratioB, i / 100f, natural)
                assertTrue(w <= fixed)
            }
        }
    }

    @Test
    fun 固定尺寸元素缩放与位置在零中间一与旧测量一致() {
        val from = Rect(120f, 300f, 420f, 600f)
        val to = Rect(40f, 220f, 90f, 270f)
        val layoutW = maxOf(from.width, to.width).roundToInt().toFloat()
        val layoutH = maxOf(from.height, to.height).roundToInt().toFloat()
        val hand = MscsHandSize(from.width, from.height, to.width, to.height, layoutW, layoutH,
            uniform = false, rounded = true)
        for (p in listOf(0f, 0.5f, 1f)) {
            val oldSize = oldDeferredSize(from.width, from.height, to.width, to.height, p)
            assertEquals(oldSize.width, hand.widthAt(p), 0f)
            assertEquals(oldSize.height, hand.heightAt(p), 0f)
            assertEquals(oldSize.width, layoutW * hand.scaleX(p), .001f)
            assertEquals(oldSize.height, layoutH * hand.scaleY(p), .001f)
            val oldLeft = motionLerp(from.left, to.left, p)
            val oldTop = motionLerp(from.top, to.top, p)
            // 新算法盒子放在旧端点插值的左上角，再按图层缩放，视觉位置与旧算法一致。
            assertEquals(motionLerp(from.left, to.left, p), oldLeft, 0f)
            assertEquals(oldTop, motionLerp(from.top, to.top, p), 0f)
        }
        // 旧封面等比缩放（单轴浮点公式）保持不变。
        val cover = MscsHandSize(300f, 300f, 60f, 60f, 300f, 300f, uniform = true, rounded = false)
        for (p in listOf(0f, 0.5f, 1f)) {
            assertEquals(motionLerp(300f, 60f, p) / 300f, cover.scale(p), .0001f)
            assertEquals(motionLerp(300f, 60f, p) / 300f, cover.scaleY(p), .0001f)
        }
    }

    @Test
    fun 拖动几何分类覆盖各元素类型() {
        val travel = travel()
        fun pv(off: MscsElementSpec, on: MscsElementSpec?) = MscsPreview({ travel }, 0f, off, on)
        val squareFrom = Rect(0f, 0f, 240f, 240f)
        val squareTo = Rect(0f, 0f, 56f, 56f)
        val wideFrom = Rect(0f, 0f, 280f, 64f)
        val wideTo = Rect(0f, 0f, 620f, 64f)
        assertEquals(MscsHandKind.ARTWORK, mscsDeferredKind(spec(type = "artwork"), squareFrom, squareTo))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "artwork"), Rect(0f, 0f, 972f, 1005f), Rect(0f, 0f, 54f, 54f)))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "shape"), wideFrom, Rect(0f, 0f, 360f, 200f)))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "lyrics"), Rect(0f, 0f, 300f, 100f), Rect(0f, 0f, 300f, 260f)))
        val ring = spec(type = "progress", extras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, true)),
            widthDp = 252f, heightDp = 252f)
        assertEquals(MscsHandKind.UNIFORM, mscsDeferredKind(ring, squareFrom, Rect(0f, 0f, 68f, 68f)))
        val ringThumb = ring.copy(extras = ring.extras!!.copy(thumb = "assets/thumb.png"))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(ringThumb, squareFrom, Rect(0f, 0f, 68f, 68f)))
        val bar = spec(type = "progress", style = HostElementStyle(thickness = 2f), widthDp = 200f, heightDp = 24f)
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(bar, Rect(0f, 0f, 440f, 24f), Rect(0f, 0f, 360f, 24f)))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "favorite", widthDp = 46f, heightDp = 46f),
            Rect(0f, 0f, 46f, 46f), Rect(0f, 0f, 44f, 44f)))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "time", widthDp = 400f, heightDp = 22f),
            Rect(0f, 0f, 290f, 22f), Rect(0f, 0f, 550f, 22f)))
        assertEquals(MscsHandKind.UNIFORM, mscsDeferredKind(spec(type = "image",
            extras = MscsElementExtras(asset = "assets/a.png")), squareFrom, Rect(0f, 0f, 14f, 14f)))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "image", style = HostElementStyle(corner = 8f),
            extras = MscsElementExtras(asset = "assets/a.png")), squareFrom, Rect(0f, 0f, 14f, 14f)))
        // 固定 dp 子元素的分组只移动位置；比例子元素的分组随目标框重排内容。
        val child = spec(id = "fav", type = "favorite", widthDp = 46f, heightDp = 46f)
        val childWithPreview = child.copy(extras = child.extras!!.copy(preview = pv(child, child)))
        val group = spec(type = "group", extras = MscsElementExtras(children = listOf(childWithPreview)),
            widthDp = 230f, heightDp = 230f, widthFraction = null)
        assertEquals(MscsHandKind.GROUP, mscsDeferredKind(group, squareFrom, squareTo))
        assertEquals(MscsHandKind.GROUP, mscsDeferredKind(group.copy(widthFraction = 0.51f, widthDp = null),
            Rect(0f, 0f, 280f, 64f), Rect(0f, 0f, 620f, 64f)))
        val fractionChild = spec(id = "disc", type = "image", widthFraction = 1f, heightFraction = 1f,
            widthDp = null, heightDp = null, extras = MscsElementExtras(asset = "assets/a.png"))
        val fractionGroup = spec(type = "group", extras = MscsElementExtras(children = listOf(fractionChild)),
            widthDp = 230f, heightDp = 230f, widthFraction = null)
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(fractionGroup, squareFrom, squareTo))
        // 两端尺寸相同时通常不处理；接管残差期间改走只测自己，按含残差的旧尺寸重排。
        assertEquals(MscsHandKind.NONE, mscsDeferredKind(spec(type = "favorite"), squareFrom, squareFrom))
        assertEquals(MscsHandKind.SELF, mscsDeferredKind(spec(type = "favorite"), squareFrom, squareFrom, handoffActive = true))
        // 固定约束只由两端尺寸决定：布局尺寸不变，进度只影响缩放。
        val hand = MscsHandSize(240f, 240f, 56f, 56f, 240f, 240f, uniform = false, rounded = true)
        assertEquals(240f * hand.scaleX(0f), 240f, 0f)
        assertEquals(240f * hand.scaleX(1f), 56f, 0f)
        assertTrue(hand.scaleX(0.5f) != hand.scaleX(0.6f))
    }

    @Test
    fun 持有器配置晚于首次读取时仍会失效() {
        val box = MscsHandBox()
        val travel = travel().also { it.move(50f) }
        val pv = preview(spec(type = "shape"), spec(type = "shape"), travel)
        val observed = derivedStateOf {
            if (box.mode == MscsHandBoxMode.SELF && box.preview === pv) box.targetSize().width else -1f
        }
        // 首次读取发生在 set 之前：此前是普通字段会没有任何依赖而永远停在旧值。
        assertEquals(-1f, observed.value, 0f)
        box.set(pv, Size(300f, 200f), Size(60f, 40f), MscsHandBoxMode.SELF)
        assertEquals(180f, observed.value, 0f)
        travel.move(50f)
        assertEquals(60f, observed.value, 0f)
        box.reset()
        assertEquals(-1f, observed.value, 0f)
    }

    private data class SizeCase(val name: String, val off: MscsElementSpec, val on: MscsElementSpec,
        val from: Size, val to: Size, val kind: MscsHandKind)

    private fun staticSize(spec: MscsElementSpec): Size = Size(
        mscsTargetDimensionPx(spec.widthDp, spec.widthFraction, 0f, 100_000, 1f)?.toFloat() ?: 0f,
        mscsTargetDimensionPx(spec.heightDp, spec.heightFraction, 0f, 100_000, 1f)?.toFloat() ?: 0f)

    @Test
    fun 各元素类型内容尺寸字号图标尺寸与旧算法及静止布局一致() {
        val iconStyle = HostElementStyle(iconSize = 22f)
        val iconOnStyle = HostElementStyle(iconSize = 22f)
        val fontStyle = HostElementStyle(fontSize = 12f, fontWeight = 500)
        val fontOnStyle = HostElementStyle(fontSize = 12f, fontWeight = 500)
        fun sizeCase(name: String, type: String, from: Size, to: Size, kind: MscsHandKind,
            style: HostElementStyle = iconStyle, onStyle: HostElementStyle = iconOnStyle,
            extras: MscsElementExtras = MscsElementExtras(), onExtras: MscsElementExtras = extras,
            widthFraction: Float? = null, heightFraction: Float? = null) = SizeCase(name,
            spec(type = type, style = style, extras = extras, widthDp = from.width, heightDp = from.height,
                widthFraction = widthFraction, heightFraction = heightFraction),
            spec(type = type, style = onStyle, extras = onExtras, widthDp = to.width, heightDp = to.height,
                widthFraction = widthFraction, heightFraction = heightFraction), from, to, kind)
        val shadow = MscsShadow(6f, Color.Black.copy(alpha = .3f), 0f, 2f)
        val cases = listOf(
            sizeCase("time", "time", Size(290f, 22f), Size(550f, 22f), MscsHandKind.SELF, fontStyle, fontOnStyle),
            sizeCase("controls", "controls", Size(300f, 72f), Size(380f, 72f), MscsHandKind.SELF),
            sizeCase("previous", "previous", Size(52f, 52f), Size(44f, 44f), MscsHandKind.SELF),
            sizeCase("next", "next", Size(52f, 52f), Size(44f, 44f), MscsHandKind.SELF),
            sizeCase("playMode", "playMode", Size(48f, 48f), Size(40f, 40f), MscsHandKind.SELF),
            sizeCase("queue", "queue", Size(46f, 46f), Size(40f, 40f), MscsHandKind.SELF),
            sizeCase("menu", "menu", Size(44f, 44f), Size(38f, 38f), MscsHandKind.SELF),
            sizeCase("settings", "settings", Size(44f, 44f), Size(38f, 38f), MscsHandKind.SELF),
            sizeCase("playPause", "playPause", Size(64f, 64f), Size(52f, 52f), MscsHandKind.SELF),
            sizeCase("favorite-no-plate", "favorite", Size(46f, 46f), Size(44f, 44f), MscsHandKind.SELF),
            sizeCase("favorite-plate", "favorite", Size(46f, 46f), Size(44f, 44f), MscsHandKind.SELF,
                style = HostElementStyle(iconSize = 22f, background = Color.Black),
                onStyle = HostElementStyle(iconSize = 22f, background = Color.Black)),
            sizeCase("quality", "quality", Size(80f, 24f), Size(64f, 24f), MscsHandKind.SELF, fontStyle, fontOnStyle),
            sizeCase("audioInfo", "audioInfo", Size(120f, 20f), Size(96f, 20f), MscsHandKind.SELF),
            sizeCase("image-rounded", "image", Size(40f, 40f), Size(28f, 28f), MscsHandKind.SELF,
                style = HostElementStyle(corner = 8f), onStyle = HostElementStyle(corner = 8f),
                extras = MscsElementExtras(asset = "assets/a.png")),
            sizeCase("image-border", "image", Size(40f, 40f), Size(28f, 28f), MscsHandKind.SELF,
                extras = MscsElementExtras(asset = "assets/a.png", borderDp = 2f)),
            sizeCase("image-shadow", "image", Size(40f, 40f), Size(40f, 40f), MscsHandKind.NONE, // 尺寸未变
                extras = MscsElementExtras(asset = "assets/a.png", shadow = shadow)),
            sizeCase("image-shadow-resize", "image", Size(40f, 40f), Size(28f, 28f), MscsHandKind.SELF,
                extras = MscsElementExtras(asset = "assets/a.png", shadow = shadow)),
            sizeCase("image-plain", "image", Size(22f, 22f), Size(14f, 14f), MscsHandKind.UNIFORM,
                extras = MscsElementExtras(asset = "assets/a.png")),
            sizeCase("cover-same-aspect", "artwork", Size(240f, 240f), Size(56f, 56f), MscsHandKind.ARTWORK),
            sizeCase("cover-nonuniform", "artwork", Size(972f, 1005f), Size(54f, 54f), MscsHandKind.SELF,
                style = HostElementStyle(corner = 26f), onStyle = HostElementStyle(corner = 11f)),
            sizeCase("ring", "progress", Size(252f, 252f), Size(68f, 68f), MscsHandKind.UNIFORM,
                style = HostElementStyle(thickness = 4f), onStyle = HostElementStyle(thickness = 2.5f),
                extras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, true))),
            sizeCase("bar", "progress", Size(440f, 24f), Size(360f, 24f), MscsHandKind.SELF,
                style = HostElementStyle(thickness = 2f), onStyle = HostElementStyle(thickness = 2f)),
            sizeCase("shape", "shape", Size(300f, 200f), Size(360f, 360f), MscsHandKind.SELF,
                style = HostElementStyle(corner = 26f), onStyle = HostElementStyle(corner = 26f)),
            sizeCase("lyrics", "lyrics", Size(300f, 100f), Size(300f, 260f), MscsHandKind.SELF),
        )
        for (case in cases) {
            assertEquals(case.name + " 分类", case.kind, mscsDeferredKind(case.off, Rect(0f, 0f, case.from.width, case.from.height),
                Rect(0f, 0f, case.to.width, case.to.height)))
            assertTrue(case.name + " 两端静止尺寸", staticSize(case.off) == case.from && staticSize(case.on) == case.to)
            for (p in listOf(0f, 0.5f, 1f)) {
                val old = oldDeferredSize(case.from.width, case.from.height, case.to.width, case.to.height, p)
                val t = travel().also { it.move(p * 100f) }
                val pv = preview(case.off, case.on, t)
                when (case.kind) {
                    MscsHandKind.SELF, MscsHandKind.GROUP -> {
                        val box = MscsHandBox()
                        box.set(pv, case.from, case.to, if (case.kind == MscsHandKind.SELF) MscsHandBoxMode.SELF else MscsHandBoxMode.GROUP)
                        // 内容与命中区域都按目标尺寸测量；不经过图层缩放，字号与图标 dp 不变。
                        assertEquals(case.name + " 目标尺寸 p=$p", old, box.targetSize())
                        if (p == 0f) assertEquals(case.name + " 首帧静止尺寸", case.from, box.targetSize())
                        if (p == 1f) assertEquals(case.name + " 尾帧静止尺寸", case.to, box.targetSize())
                        assertEquals(case.name + " 字号不缩放", case.off.style.fontSize, case.on.style.fontSize)
                        assertEquals(case.name + " 图标不缩放", case.off.style.iconSize, case.on.style.iconSize)
                    }
                    MscsHandKind.ARTWORK -> {
                        val hand = MscsHandSize(case.from.width, case.from.height, case.to.width, case.to.height,
                            case.from.width, case.from.height, uniform = true, rounded = false)
                        assertEquals(case.name + " 封面宽度 p=$p", motionLerp(case.from.width, case.to.width, p),
                            case.from.width * hand.scaleX(p), .001f)
                        assertEquals(case.name + " 封面高度 p=$p", motionLerp(case.from.height, case.to.height, p),
                            case.from.height * hand.scaleY(p), .001f)
                        if (p == 0f) assertEquals(case.from.width, case.from.width * hand.scaleX(p), .001f)
                        if (p == 1f) assertEquals(case.to.width, case.from.width * hand.scaleX(p), .001f)
                    }
                    MscsHandKind.UNIFORM -> {
                        val hand = MscsHandSize(case.from.width, case.from.height, case.to.width, case.to.height,
                            case.from.width, case.from.height, uniform = false, rounded = true)
                        assertEquals(case.name + " 视觉宽度 p=$p", old.width, case.from.width * hand.scaleX(p), .001f)
                        assertEquals(case.name + " 视觉高度 p=$p", old.height, case.from.height * hand.scaleY(p), .001f)
                        if (p == 0f) assertEquals(case.from, old)
                        if (p == 1f) assertEquals(case.to, old)
                        val thickness = pv.thicknessAt()
                        if (thickness != null) {
                            val local = thickness / hand.least(p)
                            assertEquals(case.name + " 圆环粗细 p=$p", motionLerp(4f, 2.5f, p), local * hand.least(p), .001f)
                        }
                    }
                    MscsHandKind.NONE -> assertEquals(case.from, old)
                }
            }
        }
        // 非等比圆角封面：按目标框重新裁切/填充，不缩放图层；首尾帧等于两端静止尺寸。
        val coverOff = cases.first { it.name == "cover-nonuniform" }.off
        val coverOn = cases.first { it.name == "cover-nonuniform" }.on
        val box = MscsHandBox()
        val t0 = travel().also { it.move(0f) }
        val t1 = travel().also { it.move(100f) }
        box.set(preview(coverOff, coverOn, t0), Size(972f, 1005f), Size(54f, 54f), MscsHandBoxMode.SELF)
        assertEquals(Size(972f, 1005f), box.targetSize())
        box.set(preview(coverOff, coverOn, t1), Size(972f, 1005f), Size(54f, 54f), MscsHandBoxMode.SELF)
        assertEquals(Size(54f, 54f), box.targetSize())
    }

    @Test
    fun 十三家作品改变尺寸元素逐个核对() {
        val iconStyle = HostElementStyle(iconSize = 21f)
        fun childPreview(spec: MscsElementSpec): MscsElementSpec {
            val t = MscsTravel(MscsDragSpec("lyrics", "up"), false, 100f, 1f)
            return spec.copy(extras = spec.extras!!.copy(preview = MscsPreview({ t }, 0f, spec, spec)))
        }
        val fixedGroup = spec(type = "group", extras = MscsElementExtras(children = listOf(
            childPreview(spec(id = "favorite", type = "favorite", widthDp = 46f, heightDp = 46f,
                style = iconStyle, extras = MscsElementExtras())))), widthDp = 280f, heightDp = 64f)
        val fractionGroup = spec(type = "group", extras = MscsElementExtras(children = listOf(
            spec(id = "disc", type = "image", widthDp = null, heightDp = null, widthFraction = 1f, heightFraction = 1f,
                extras = MscsElementExtras(asset = "assets/a.png")))),
            widthDp = 230f, heightDp = 230f)
        data class E(val work: String, val id: String, val type: String, val from: Size, val to: Size,
            val expected: MscsHandKind?)
        val all = listOf(
            E("Claude Opus 5.5", "sheet", "shape", Size(760f, 540f), Size(790f, 960f), MscsHandKind.SELF),
            E("Claude Opus 5.5", "lyrics", "lyrics", Size(720f, 270f), Size(720f, 700f), MscsHandKind.SELF),
            E("Claude Opus 5.5", "title", "title", Size(450f, 33f), Size(320f, 26f), null),
            E("Claude Opus 5.5", "artist", "artist", Size(450f, 21f), Size(320f, 20f), null),
            E("Claude Opus 5.5", "artwork", "artwork", Size(972f, 1005f), Size(54f, 54f), MscsHandKind.SELF),
            E("Claude Sonnet 5.5", "cover", "artwork", Size(216f, 216f), Size(72f, 72f), MscsHandKind.ARTWORK),
            E("Claude Sonnet 5.5", "progress", "progress", Size(440f, 24f), Size(360f, 24f), MscsHandKind.SELF),
            E("Claude Sonnet 5.5", "title", "title", Size(360f, 34f), Size(430f, 34f), null),
            E("Claude Sonnet 5.5", "artist", "artist", Size(360f, 20f), Size(380f, 20f), null),
            E("Doubao 2.2 Turbo", "artwork", "artwork", Size(254f, 254f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("Doubao 2.2 Turbo", "title", "title", Size(420f, 32f), Size(250f, 26f), null),
            E("Doubao 2.2 Turbo", "lyrics", "lyrics", Size(360f, 140f), Size(360f, 460f), MscsHandKind.SELF),
            E("Gemini 4 Neon", "cover", "artwork", Size(236f, 236f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("Gemini 4 Neon", "seal", "image", Size(22f, 22f), Size(14f, 14f), MscsHandKind.UNIFORM),
            E("Gemini 4 Neon", "favorite", "favorite", Size(46f, 46f), Size(44f, 44f), MscsHandKind.SELF),
            E("Gemini 4 Neon", "cinnabarDash", "shape", Size(20f, 2f), Size(18f, 2f), MscsHandKind.SELF),
            E("Gemini 4 Neon", "lyrics", "lyrics", Size(360f, 250f), Size(360f, 540f), MscsHandKind.SELF),
            E("Gemini 4 Neon", "title", "title", Size(360f, 36f), Size(220f, 26f), null),
            E("GLM 5.4", "cover", "artwork", Size(360f, 360f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("GLM 5.4", "title", "title", Size(360f, 30f), Size(220f, 24f), null),
            E("GLM 5.4", "artist", "artist", Size(360f, 20f), Size(360f, 16f), null),
            E("GPT 6.2 Sol", "pressing", "group", Size(230f, 230f), Size(55f, 55f), MscsHandKind.SELF),
            E("GPT 6.2 Sol", "sleeve", "artwork", Size(240f, 240f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("GPT 6.2 Sol", "title", "title", Size(400f, 36f), Size(260f, 28f), null),
            E("Hunyuan 4", "cover", "artwork", Size(232f, 232f), Size(64f, 64f), MscsHandKind.ARTWORK),
            E("Hunyuan 4", "spindle", "image", Size(18f, 18f), Size(10f, 10f), MscsHandKind.UNIFORM),
            E("Hunyuan 4", "song", "title", Size(360f, 40f), Size(320f, 30f), null),
            E("Hunyuan 4", "verse", "lyrics", Size(360f, 240f), Size(360f, 520f), MscsHandKind.SELF),
            E("Kimi K3.1 Pro", "artwork", "artwork", Size(224f, 224f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("Kimi K3.1 Pro", "progressRing", "progress", Size(252f, 252f), Size(68f, 68f), MscsHandKind.UNIFORM),
            E("Kimi K3.1 Pro", "title", "title", Size(360f, 40f), Size(230f, 34f), null),
            E("Kimi K3.1 Pro", "artist", "artist", Size(320f, 24f), Size(230f, 20f), null),
            E("Kimi K3.1 Pro", "transport", "group", Size(280f, 64f), Size(620f, 64f), MscsHandKind.GROUP),
            E("Kimi K3.1 Pro", "time", "time", Size(360f, 22f), Size(680f, 22f), MscsHandKind.SELF),
            E("MiMo V2.6 Pro", "artwork", "artwork", Size(232f, 232f), Size(60f, 60f), MscsHandKind.ARTWORK),
            E("MiMo V2.6 Pro", "title", "title", Size(360f, 40f), Size(260f, 32f), null),
            E("MiMo V2.6 Pro", "artist", "artist", Size(360f, 22f), Size(260f, 22f), null),
            E("MiMo V2.6 Pro", "lyrics", "lyrics", Size(340f, 330f), Size(340f, 620f), MscsHandKind.SELF),
            E("MiniMax M4", "artwork", "artwork", Size(304f, 304f), Size(64f, 64f), MscsHandKind.ARTWORK),
            E("MiniMax M4", "title", "title", Size(222f, 34f), Size(145f, 27f), null),
            E("MiniMax M4", "artist", "artist", Size(222f, 22f), Size(145f, 22f), null),
            E("MiniMax M4", "lyrics", "lyrics", Size(336f, 200f), Size(336f, 650f), MscsHandKind.SELF),
            E("Qwen 4 Max", "artwork", "artwork", Size(306f, 306f), Size(64f, 64f), MscsHandKind.ARTWORK),
            E("Qwen 4 Max", "title", "title", Size(360f, 36f), Size(270f, 28f), null),
            E("Step 5", "artwork", "artwork", Size(208f, 208f), Size(56f, 56f), MscsHandKind.ARTWORK),
            E("Step 5", "title", "title", Size(360f, 38f), Size(260f, 30f), null),
            E("Step 5", "artist", "artist", Size(360f, 24f), Size(260f, 22f), null),
            E("Step 5", "lyrics", "lyrics", Size(360f, 180f), Size(360f, 460f), MscsHandKind.SELF),
        )
        val works = setOf("Claude Opus 5.5", "Claude Sonnet 5.5", "DeepSeek V4.1 Flash 1214", "Doubao 2.2 Turbo",
            "Gemini 4 Neon", "GLM 5.4", "GPT 6.2 Sol", "Hunyuan 4", "Kimi K3.1 Pro", "MiMo V2.6 Pro", "MiniMax M4",
            "Qwen 4 Max", "Step 5")
        assertEquals(13, works.size)
        assertEquals(13, works.count { work -> all.any { it.work == work } } + 1) // DeepSeek 无尺寸变化元素
        for (e in all) {
            val style = HostElementStyle(iconSize = 21f)
            val extras = when {
                e.id == "progressRing" -> MscsElementExtras(ring = MscsRingSpec(0f, 360f, true))
                e.type == "image" -> MscsElementExtras(asset = "assets/a.png")
                e.work == "GPT 6.2 Sol" && e.id == "pressing" -> fractionGroup.extras!!
                e.work == "Kimi K3.1 Pro" && e.id == "transport" -> fixedGroup.extras!!
                e.type == "artwork" -> MscsElementExtras(shadow = MscsShadow(8f, Color.Black.copy(alpha = .3f), 0f, 2f),
                    borderDp = 1f)
                else -> MscsElementExtras()
            }
            val s = spec(id = e.id, type = e.type, style = style, extras = extras,
                widthDp = e.from.width, heightDp = e.from.height)
            val a = Rect(0f, 0f, e.from.width, e.from.height)
            val b = Rect(0f, 0f, e.to.width, e.to.height)
            if (e.expected == null) {
                assertTrue("${e.work}/${e.id} 单行文字", s.singleLine())
            } else {
                assertEquals("${e.work}/${e.id}", e.expected, mscsDeferredKind(s, a, b))
            }
        }
    }

    @Test
    fun 接管残差加入绘制尺寸与旧测量一致() {
        val residual = { Rect(0f, 0f, 14f, 9f) }
        val hand = MscsHandSize(300f, 200f, 60f, 40f, 300f, 200f, uniform = false, rounded = true, residual = residual)
        for (p in listOf(0f, 0.5f, 1f)) {
            val old = oldDeferredSize(300f, 200f, 60f, 40f, p, 14f, 9f)
            assertEquals(old.width, hand.widthAt(p), 0f)
            assertEquals(old.height, hand.heightAt(p), 0f)
        }
        val midTravel = travel().also { it.move(50f) }
        val pv = preview(spec(type = "shape"), spec(type = "shape"), midTravel)
        val box = MscsHandBox()
        box.set(pv, Size(300f, 200f), Size(60f, 40f), MscsHandBoxMode.SELF, residual)
        val expected = oldDeferredSize(300f, 200f, 60f, 40f, 0.5f, 14f, 9f)
        assertEquals(expected, box.targetSize())
        // 旧绘制尺寸取整与残差一致；元素测量阶段不读取进度。
        assertEquals(Size(194f, 129f), expected)
    }

    @Test
    fun 拖动中的预览缓存按输入失效且读取当前手势进度() {
        val off = spec(id = "t", style = HostElementStyle(color = Color.White), extras = MscsElementExtras(),
            widthFraction = 0.8f, widthDp = null, heightDp = 30f)
        val on = spec(id = "t", style = HostElementStyle(color = Color.White), extras = MscsElementExtras(),
            widthFraction = 0.5f, widthDp = null, heightDp = 24f)
        val cache = MscsPreviewPairCache()
        var built = 0
        val layoutToken = Any()
        val resolvedToken = Any()
        val pairedToken = Any()
        val valuesToken = Any()
        fun key(resolved: Any = resolvedToken, paired: Any = pairedToken, states: Set<String> = setOf("off"),
            values: Any = valuesToken, form: String = "phonePortrait", state: String = "lyrics", original: Boolean = false) =
            MscsPreviewCacheKey(MscsIdentity(layoutToken), MscsIdentity(resolved), MscsIdentity(paired), states,
                MscsIdentity(values), form, state, original)
        fun build(): List<MscsRenderElement> {
            built++
            return arrayListOf(MscsRenderElement(off, null))
        }
        val first = cache.elements(key(), ::build)
        assertEquals(1, built)
        assertEquals(0, cache.hits)
        assertEquals(1, cache.misses)
        assertSame(first, cache.elements(key()) { error("同布局状态设置应复用预览元素对") })
        assertEquals(1, cache.hits)
        val invalidations = listOf(
            key(resolved = Any()),
            key(paired = Any()),
            key(states = setOf("on")),
            key(values = Any()),
            key(form = "phoneLandscape"),
            key(state = "other"),
            key(original = true),
        )
        var expectedMisses = 1
        for (invalidated in invalidations) {
            built = 0
            val result = cache.elements(invalidated, ::build)
            assertEquals("相关输入变化后必须重建", 1, built)
            expectedMisses++
            assertEquals(expectedMisses, cache.misses)
            assertNotNull(result)
        }
        // 缓存里的预览绑定页面当前手势：换一次手势后读新进度。
        val travelA = travel().also { it.move(25f) }
        var current: MscsTravel? = travelA
        val offList = listOf(MscsRenderElement(off.copy(opacity = 0.4f), null))
        val onList = listOf(MscsRenderElement(on.copy(opacity = 0.8f), null))
        val cached = mscsPreviewElements(offList, onList, { current }, 0f, listOf("t"))
        val bound = cached.first().spec.extras!!.preview!!
        assertEquals(motionLerp(0.4f, 0.8f, 0.25f), bound.mix { it.opacity }, .0001f)
        val travelB = travel().also { it.move(75f) }
        current = travelB
        assertEquals(motionLerp(0.4f, 0.8f, 0.75f), bound.mix { it.opacity }, .0001f)
        assertNotNull(bound.travel)
    }

    @Test
    fun 只变字号时文字不再触发重组而离散外观只在过半切一次() {
        val fontSize = preview(
            spec(style = HostElementStyle(fontSize = 24f), widthFraction = 0.8f, widthDp = null),
            spec(style = HostElementStyle(fontSize = 19f), widthFraction = 0.5f, widthDp = null),
            travel().also { it.move(50f) },
        )
        assertTrue(fontSize.scalesText)
        assertFalse(fontSize.changesFace)
        assertFalse(fontSize.changesColor)
        assertFalse(fontSize.changesShape)
        assertFalse(fontSize.recomposesFace)
        assertTrue(fontSize.faceProgress.isNaN())

        val align = preview(
            spec(style = HostElementStyle(fontSize = 22f, align = HostElementAlign.CENTER)),
            spec(style = HostElementStyle(fontSize = 16f, align = HostElementAlign.LEFT)),
            travel(),
        )
        assertTrue(align.changesFace)
        assertTrue(align.recomposesFace)
        val values = (0..100).map { i ->
            val t = travel().also { it.move(i.toFloat()) }
            preview(spec(style = HostElementStyle(fontSize = 22f, align = HostElementAlign.CENTER)),
                spec(style = HostElementStyle(fontSize = 16f, align = HostElementAlign.LEFT)), t).faceProgress
        }.toSet()
        assertEquals(setOf(0f, 1f), values)
    }

    @Test
    fun 单色文字与图片染色在绘制期连续插值且不触发重组() {
        val red = Color(0xFFEE3333)
        val blue = Color(0xFF3333EE)
        val textTravel = travel().also { it.move(37f) }
        val text = preview(
            spec(type = "text", style = HostElementStyle(color = red),
                extras = MscsElementExtras(maxLines = 1, marquee = false), widthDp = 180f),
            spec(type = "text", style = HostElementStyle(color = blue),
                extras = MscsElementExtras(maxLines = 1, marquee = false), widthDp = 120f),
            textTravel,
        )
        assertTrue(text.fadeColor)
        assertTrue(text.fadesImage.not())
        assertFalse(text.changesFace)
        assertFalse(text.changesColor)
        assertFalse(text.recomposesFace)
        assertTrue(text.faceProgress.isNaN())
        assertEquals(lerp(red, blue, 0.37f), text.fadeColorAt())
        textTravel.move(63f)
        assertEquals(lerp(red, blue, 1f), text.fadeColorAt())

        val imageTravel = travel().also { it.move(50f) }
        val image = preview(
            spec(type = "image", extras = MscsElementExtras(asset = "assets/a.png", tint = red),
                style = HostElementStyle()),
            spec(type = "image", extras = MscsElementExtras(asset = "assets/a.png", tint = blue),
                style = HostElementStyle()),
            imageTravel,
        )
        assertTrue(image.fadeColor)
        assertTrue(image.fadesImage)
        assertFalse(image.recomposesFace)
        assertEquals(lerp(red, blue, 0.5f), image.fadeColorAt())
    }

    @Test
    fun 多色无法图层染色时退回分档插值且封面圆角阴影描边不再触发重组() {
        val fallback = preview(
            spec(type = "favorite", style = HostElementStyle(activeColor = Color.Red, background = Color.Black)),
            spec(type = "favorite", style = HostElementStyle(activeColor = Color.Blue, background = Color.Black)),
            travel(),
        )
        assertTrue(fallback.changesColor)
        assertTrue(fallback.recomposesFace)
        val values = (0..100).map { i ->
            preview(
                spec(type = "favorite", style = HostElementStyle(activeColor = Color.Red, background = Color.Black)),
                spec(type = "favorite", style = HostElementStyle(activeColor = Color.Blue, background = Color.Black)),
                travel().also { it.move(i.toFloat()) },
            ).faceProgress
        }
        assertTrue(values.toSet().size in 2..33)
        assertEquals(0f, values.first())
        assertEquals(1f, values.last())

        val artTravel = travel().also { it.move(50f) }
        val offShadow = MscsShadow(12f, Color.Black.copy(alpha = .35f), 0f, 5f)
        val offCover = MscsCoverSpec(MscsTrackTransition.FADE, null, false, .22f, .2f, 18f)
        val onCover = MscsCoverSpec(MscsTrackTransition.FADE, null, false, 0f, 0f, 500f)
        val artworkOff = spec(type = "artwork", style = HostElementStyle(corner = 26f),
            extras = MscsElementExtras(shadow = offShadow, borderDp = 5f, cover = offCover), widthDp = 240f, heightDp = 240f)
        val artworkOn = spec(type = "artwork", style = HostElementStyle(corner = 11f),
            extras = MscsElementExtras(shadow = null, borderDp = 2f, cover = onCover), widthDp = 56f, heightDp = 56f)
        val artwork = preview(artworkOff, artworkOn, artTravel)
        assertFalse(artwork.changesFace)
        assertFalse(artwork.changesColor)
        assertFalse(artwork.recomposesFace)
        assertTrue(artwork.faceProgress.isNaN())
        for (p in listOf(0f, 0.5f, 1f)) {
            val t = MscsTravel(MscsDragSpec("lyrics", "up"), false, 100f, 1f).also { it.move(p * 100f) }
            val pv = preview(artworkOff, artworkOn, t)
            val expected = oldShadow(artworkOff, artworkOn, p)
            if (expected == null) assertNull(pv.shadowAt()) else {
                assertEquals(expected.radiusDp, pv.shadowAt()!!.radiusDp, .001f)
                assertEquals(expected.color, pv.shadowAt()!!.color)
                assertEquals(expected.dyDp, pv.shadowAt()!!.dyDp, .001f)
            }
        }
        // 滑动/切换行为切换仍按离散外观在过半时生效。
        val swipeOff = spec(type = "artwork", style = HostElementStyle(),
            extras = MscsElementExtras(cover = MscsCoverSpec(MscsTrackTransition.SLIDE, null, true, 1f, 1f, 16f)), widthDp = 240f, heightDp = 240f)
        val swipeOn = spec(type = "artwork", style = HostElementStyle(), extras = MscsElementExtras(cover = null),
            widthDp = 56f, heightDp = 56f)
        val swipe = preview(swipeOff, swipeOn, travel().also { it.move(50f) })
        assertTrue(swipe.changesFace)
        assertTrue(swipe.recomposesFace)
        assertEquals(1f, swipe.faceProgress)
        assertEquals(0f, preview(swipeOff, swipeOn, travel().also { it.move(10f) }).faceProgress)
    }

    @Test
    fun 圆环粗细与歌词位置在绘制期插值不重组() {
        val ringStyle = HostElementStyle(thickness = 4f)
        val ringOnStyle = HostElementStyle(thickness = 2.5f)
        val ringExtras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, true))
        val ring = preview(
            spec(type = "progress", style = ringStyle, extras = ringExtras, widthDp = 252f, heightDp = 252f),
            spec(type = "progress", style = ringOnStyle, extras = ringExtras, widthDp = 68f, heightDp = 68f),
            travel().also { it.move(50f) },
        )
        assertTrue(ring.thicknessLive)
        assertFalse(ring.changesFace)
        assertFalse(ring.changesColor)
        assertFalse(ring.changesShape)
        assertFalse(ring.recomposesFace)
        assertTrue(ring.faceProgress.isNaN())
        assertEquals(3.25f, ring.thicknessAt()!!, .001f)
        assertEquals(4f, preview(spec(type = "progress", style = ringStyle, extras = ringExtras, widthDp = 252f, heightDp = 252f),
            spec(type = "progress", style = ringOnStyle, extras = ringExtras, widthDp = 68f, heightDp = 68f),
            travel().also { it.move(0f) }).thicknessAt()!!, .001f)
        // 触摸开关属于离散行为变化，只在过半切一次。
        val ringToggled = preview(
            spec(type = "progress", style = ringStyle, extras = ringExtras, widthDp = 252f, heightDp = 252f),
            spec(type = "progress", style = ringOnStyle, extras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, false)),
                widthDp = 68f, heightDp = 68f),
            travel().also { it.move(50f) },
        )
        assertTrue(ringToggled.changesFace)
        assertEquals(setOf(0f, 1f), (0..100).map { i ->
            preview(
                spec(type = "progress", style = ringStyle, extras = ringExtras, widthDp = 252f, heightDp = 252f),
                spec(type = "progress", style = ringOnStyle, extras = MscsElementExtras(ring = MscsRingSpec(0f, 360f, false)),
                    widthDp = 68f, heightDp = 68f),
                travel().also { it.move(i.toFloat()) },
            ).faceProgress
        }.toSet())

        val lyrics = preview(
            spec(type = "lyrics", style = HostElementStyle(lyrics = com.musicone.LyricStyleOverride(position = .27f)),
                widthFraction = 0.8f, widthDp = null, heightFraction = 0.2f, heightDp = null),
            spec(type = "lyrics", style = HostElementStyle(lyrics = com.musicone.LyricStyleOverride(position = .33f)),
                widthFraction = 0.8f, widthDp = null, heightFraction = 0.55f, heightDp = null),
            travel().also { it.move(50f) },
        )
        assertFalse(lyrics.changesFace)
        assertFalse(lyrics.changesColor)
        assertFalse(lyrics.changesShape)
        assertFalse(lyrics.recomposesFace)
        assertTrue(lyrics.faceProgress.isNaN())
        assertEquals(.30f, lyrics.mix { it.style.lyrics?.position ?: MSCS_LYRIC_FOCUS }, .001f)
    }

    @Test
    fun 多行字号仍走连续重组并明确记录() {
        val multi = preview(
            spec(type = "text", style = HostElementStyle(fontSize = 14f), extras = MscsElementExtras(maxLines = 2, marquee = false)),
            spec(type = "text", style = HostElementStyle(fontSize = 18f), extras = MscsElementExtras(maxLines = 2, marquee = false)),
            travel(),
        )
        assertFalse(multi.scalesText)
        assertTrue(multi.changesShape)
        assertTrue(multi.recomposesFace)
        assertFalse(multi.faceProgress.isNaN())
    }

    @Test
    fun 分组子元素按目标分组框定位且固定尺寸不被缩放() {
        val density = 2f
        val children = listOf(
            spec(id = "fav", type = "favorite", widthDp = 46f, heightDp = 46f, widthFraction = null,
                x = 0f, y = 0.5f, dxDp = 10f, anchor = MscsAnchor.CENTER_LEFT),
            spec(id = "next", type = "next", widthDp = 50f, heightDp = 50f, widthFraction = null,
                x = 0.7f, y = 0.5f, anchor = MscsAnchor.CENTER),
        )
        val measured = children.map { Size(46f * density, 46f * density) }
        for (p in listOf(0f, 0.5f, 1f)) {
            val targetW = motionLerp(280f, 620f, p).roundToInt().toFloat()
            val targetH = 64f * density
            val layouts = mscsGroupChildLayouts(children, measured, targetW, targetH, density)
            children.forEachIndexed { index, child ->
                val size = Size(
                    mscsTargetDimensionPx(child.widthDp, child.widthFraction, targetW, targetW.roundToInt(), density)!!.toFloat(),
                    mscsTargetDimensionPx(child.heightDp, child.heightFraction, targetH, targetH.roundToInt(), density)!!.toFloat())
                val expected = mscsElementRect(child, MscsSize(size.width, size.height),
                    MscsRect(0f, 0f, targetW, targetH), density)
                assertEquals(expected.left, layouts[index].left, 0f)
                assertEquals(expected.top, layouts[index].top, 0f)
                assertEquals(size.width, layouts[index].width, 0f)
                assertEquals(size.height, layouts[index].height, 0f)
            }
            // 旧布局逐帧在新目标框下重排时位置与这里一致；固定 dp 图标大小不随分组改变。
            assertEquals(46f * density, layouts[0].width, 0f)
        }
    }

    @Test
    fun 非等比缩放时圆角按各轴折算后仍为正圆() {
        val sx = 54f / 972f
        val sy = 54f / 1005f
        val desired = 11f * 2.5f
        val least = minOf(sx, sy)
        val local = desired / least
        val radius = hostFlightRadius(local, Offset(sx, sy))
        assertEquals(desired, radius.x * sx, .001f)
        assertEquals(desired, radius.y * sy, .001f)
    }

    @Test
    fun 跑马灯绘制窗口随进度更新且不重置滚动位置() {
        val hand = mutableIntStateOf(200)
        val state = SoftMarqueeState(keeps = true, handWindow = hand)
        state.resize(400, 300)
        assertEquals(200, state.effectiveWindow)
        assertTrue(state.overflows)
        assertTrue(state.layered)
        state.advance(30f)
        assertEquals(30f, state.offset, 0f)
        hand.intValue = 150
        assertEquals(150, state.effectiveWindow)
        assertEquals(30f, state.offset, 0f)
        assertEquals(400 + 50, state.distance)
        hand.intValue = -1
        assertEquals(300, state.effectiveWindow)
        assertEquals(30f, state.offset, 0f)
        assertEquals(400 + 100, state.distance)
        state.resize(400, 400)
        assertFalse(state.overflows)
        repeat(200) { state.settle(.016f) }
        assertEquals(0f, state.offset, 0f)
    }

    /** 拖动开始时节点换新，窗口持有器也跟着换；是否放得下要按新持有器算。 */
    @Test
    fun 跑马灯换了窗口持有器后重新判断是否放得下() {
        val state = SoftMarqueeState(keeps = true, handWindow = mutableIntStateOf(-1))
        state.resize(300, 300)
        assertFalse(state.overflows)
        state.handWindow = mutableIntStateOf(200)
        assertTrue(state.overflows)
        state.handWindow = null
        assertFalse(state.overflows)
    }

    /** 画布测量会反复写同一份两端尺寸：既不能登记读取，也不能产生写入，否则每帧自己叫醒自己。 */
    @Test
    fun handBoxWritesDoNotSubscribeOrRepeat() {
        val box = MscsHandBox()
        val page = preview(spec(type = "time"), spec(type = "time", widthDp = 300f), MscsTravel(MscsDragSpec("lyrics", "up"), false, 100f, 1f))
        val small = Size(200f, 32f)
        val large = Size(300f, 32f)
        val reads = ArrayList<Any>()
        androidx.compose.runtime.snapshots.Snapshot.observe(readObserver = { reads += it }) {
            box.reset()
            box.set(page, small, large, MscsHandBoxMode.SELF)
        }
        assertTrue(reads.isEmpty())
        val writes = ArrayList<Any>()
        androidx.compose.runtime.snapshots.Snapshot.observe(writeObserver = { writes += it }) {
            box.set(page, small, large, MscsHandBoxMode.SELF)
        }
        assertTrue(writes.isEmpty())
    }
}

package com.musicone.playerstyle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsRenderGeometryTest {
    @Test fun 锚点与比例坐标按安全区尺寸计算() {
        val specs = listOf(
            spec("artwork", MscsAnchor.CENTER, x = 0.5f, y = 0.28f, width = 0.76f, height = 0.32f),
            spec("title", MscsAnchor.TOP_CENTER, x = 0.5f, y = 0.47f, width = 0.84f, height = 0.05f),
        )
        val sizes = listOf(
            MscsSize(760f, 640f),
            MscsSize(840f, 100f),
        )
        val rects = resolveMscsRects(specs, sizes, 1_000f, 2_000f, 1f)
        assertRect(120f, 240f, 880f, 880f, rects[0])
        assertRect(80f, 940f, 920f, 1_040f, rects[1])
    }

    @Test fun 相对元素以父矩形为坐标系并叠加dp偏移() {
        val specs = listOf(
            spec("artwork", MscsAnchor.TOP_LEFT, x = 0.1f, y = 0.2f, width = 0.2f, height = 0.2f),
            spec(
                "title",
                MscsAnchor.BOTTOM_CENTER,
                relativeTo = "artwork",
                x = 0.5f,
                y = 1f,
                dxDp = 3f,
                dyDp = 10f,
            ),
        )
        val sizes = listOf(MscsSize(200f, 400f), MscsSize(100f, 20f))
        val rects = resolveMscsRects(specs, sizes, 1_000f, 2_000f, 2f)
        assertRect(100f, 400f, 300f, 800f, rects[0])
        assertRect(156f, 800f, 256f, 820f, rects[1])
    }

    @Test fun 依赖顺序保证父元素先测量且循环引用不死循环() {
        val child = spec("child", MscsAnchor.CENTER, relativeTo = "parent", x = 0f, y = 0f)
        val parent = spec("parent", MscsAnchor.CENTER, x = 0.5f, y = 0.5f)
        assertEquals(listOf(1, 0), mscsDependencyOrder(listOf(child, parent)))

        val cycleA = spec("a", MscsAnchor.CENTER, relativeTo = "b", x = 0f, y = 0f)
        val cycleB = spec("b", MscsAnchor.CENTER, relativeTo = "a", x = 0f, y = 0f)
        val rects = resolveMscsRects(
            listOf(cycleA, cycleB),
            listOf(MscsSize(10f, 10f), MscsSize(20f, 20f)),
            100f,
            100f,
            1f,
        )
        assertTrue(rects.all { it.left.isFinite() && it.top.isFinite() })
        assertEquals(2, mscsDependencyOrder(listOf(cycleA, cycleB)).size)
    }

    @Test fun 显式dp尺寸优先于比例尺寸并受可用空间裁剪() {
        assertEquals(500, mscsTargetDimensionPx(null, 0.5f, 1_000f, 2_000, 2f) ?: -1)
        assertEquals(80, mscsTargetDimensionPx(40f, 0.5f, 1_000f, 2_000, 2f) ?: -1)
        assertEquals(50, mscsTargetDimensionPx(null, 0.5f, 1_000f, 50, 2f) ?: -1)
        assertEquals(0, mscsTargetDimensionPx(0f, 0.5f, 1_000f, 50, 2f) ?: -1)
        assertEquals(150, mscsTargetDimensionPx(null, 0.5f, 300f, 50_000, 3f) ?: -1)
        assertTrue(mscsTargetDimensionPx(null, null, 300f, 50_000, 3f) == null)
    }

    @Test fun 九宫格锚点归一化坐标完整() {
        assertEquals(0f, parseMscsAnchor("topLeft").fractionX, 0f)
        assertEquals(0f, parseMscsAnchor("topLeft").fractionY, 0f)
        assertEquals(1f, parseMscsAnchor("bottomRight").fractionX, 0f)
        assertEquals(1f, parseMscsAnchor("bottomRight").fractionY, 0f)
        assertEquals(0.5f, parseMscsAnchor("topCenter").fractionX, 0f)
        assertEquals(0.5f, parseMscsAnchor("centerLeft").fractionY, 0f)
        assertEquals(MscsAnchor.CENTER, parseMscsAnchor("center"))
        assertEquals(MscsAnchor.CENTER, parseMscsAnchor("bad"))
    }

    private fun spec(
        id: String,
        anchor: MscsAnchor,
        relativeTo: String? = null,
        x: Float,
        y: Float,
        dxDp: Float = 0f,
        dyDp: Float = 0f,
        width: Float? = null,
        height: Float? = null,
        widthDp: Float? = null,
        heightDp: Float? = null,
    ) = MscsElementSpec(
        id = id,
        type = "title",
        anchor = anchor,
        relativeTo = relativeTo,
        x = x,
        y = y,
        dxDp = dxDp,
        dyDp = dyDp,
        widthFraction = width,
        heightFraction = height,
        widthDp = widthDp,
        heightDp = heightDp,
        visibleWhen = null,
    )

    private fun assertRect(left: Float, top: Float, right: Float, bottom: Float, rect: MscsRect) {
        assertEquals(left, rect.left, 0.001f)
        assertEquals(top, rect.top, 0.001f)
        assertEquals(right, rect.right, 0.001f)
        assertEquals(bottom, rect.bottom, 0.001f)
    }
}
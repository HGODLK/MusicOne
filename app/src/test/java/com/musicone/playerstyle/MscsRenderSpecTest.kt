package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MscsRenderSpecTest {
    @Test fun 反向横屏缺少布局时回退到正向横屏() {
        assertEquals(
            listOf("phoneLandscapeReverse", "phoneLandscape"),
            mscsLayoutForms("phoneLandscapeReverse"),
        )
        assertEquals(listOf("phonePortrait"), mscsLayoutForms("phonePortrait"))
        assertEquals(
            listOf("phoneLandscape"),
            mscsLayoutForms("", PlayerPageForm.PHONE_LANDSCAPE),
        )
        assertEquals(
            listOf("tabletPortrait"),
            mscsLayoutForms("unknown", PlayerPageForm.TABLET),
        )
    }

    @Test fun 文字颜色可选并支持设置绑定() {
        fun layout(color: Any?) = JSONObject().put("contentColor", color).put("elements", JSONArray())
        assertNull(parseMscsLayout(layout(null), emptyMap()).contentColor)
        assertEquals(Color.Black, parseMscsLayout(layout("#000000"), emptyMap()).contentColor)
        assertEquals(Color.Black, parseMscsLayout(layout("\$ink"), mapOf("ink" to "#000000")).contentColor)
    }

    @Test fun 屏外比例坐标经过校验和渲染后仍在屏外() {
        fun rect(x: Any, y: Any, values: Map<String, Any> = emptyMap()): MscsRect {
            val layout = JSONObject().put("elements", JSONArray().put(JSONObject().put("id", "a").put("type", "artwork")
                .put("anchor", "topLeft").put("x", x).put("y", y).put("widthDp", 10).put("heightDp", 10)))
            val settings = values.keys.associateWith { JSONObject() }
            validateMscsLayout(layout, "布局", settings, emptyMap(), mscsExtendedScope(JSONObject(), settings, emptyMap()))
            return resolveMscsRects(parseMscsLayout(layout, values).elements, listOf(MscsSize(10f, 10f)), 100f, 200f, 1f).single()
        }
        assertEquals(MscsRect(-20f, 220f, -10f, 230f), rect(-0.2, 1.1))
        // 设置绑定不经过校验层的裁剪，由渲染层收到同一范围。
        assertEquals(MscsRect(-100f, 400f, -90f, 410f), rect("\$x", "\$y", mapOf("x" to -5f, "y" to 5f)))
    }

    @Test fun 解析背景与数值颜色绑定() {
        val layout = JSONObject()
            .put("background", JSONObject()
                .put("type", "gradient")
                .put("color", "\$bgColor")
                .put("endColor", "\$bgEnd")
                .put("opacity", "\$bgAlpha")
                .put("blurDp", "\$bgBlur"))
            .put("elements", JSONArray().put(JSONObject()
                .put("id", "artwork")
                .put("type", "artwork")
                .put("anchor", "center")
                .put("x", "\$x")
                .put("y", 0.5)
                .put("dx", "\$dx")
                .put("dy", 8)
                .put("width", "\$width")
                .put("heightDp", "\$heightDp")
                .put("opacity", 0.8)
                .put("blur", 4)))
        val values = mapOf<String, Any>(
            "bgColor" to "#112233",
            "bgEnd" to "#445566",
            "bgAlpha" to 0.5f,
            "bgBlur" to 12f,
            "x" to 0.25f,
            "dx" to -6,
            "width" to "0.4",
            "heightDp" to 64,
        )
        val parsed = parseMscsLayout(layout, values)
        val background = requireNotNull(parsed.background)
        assertEquals(MscsBackgroundType.GRADIENT, background.type)
        assertEquals(Color(0xFF112233), requireNotNull(background.color))
        assertEquals(Color(0xFF445566), requireNotNull(background.endColor))
        assertEquals(0.5f, background.opacity, 0f)
        assertEquals(12f, background.blurDp, 0f)

        val element = parsed.elements.single()
        assertEquals("artwork", element.id)
        assertEquals(MscsAnchor.CENTER, element.anchor)
        assertEquals(0.25f, element.x, 0f)
        assertEquals(0.5f, element.y, 0f)
        assertEquals(-6, element.dxDp.toInt())
        assertEquals(8, element.dyDp.toInt())
        assertEquals(0.4f, element.widthFraction ?: 0f, 0f)
        assertEquals(64f, element.heightDp ?: 0f, 0f)
        assertEquals(0.8f, element.opacity, 0f)
        assertEquals(4f, element.blurDp, 0f)
    }

    @Test fun 解析颜色格式与无绑定颜色() {
        assertEquals(Color(0xFFFF0000), requireNotNull(parseMscsColor("#f00", emptyMap())))
        assertEquals(Color(0x88FF0000), requireNotNull(parseMscsColor("#8f00", emptyMap())))
        assertEquals(Color(0xFF112233), requireNotNull(parseMscsColor("#112233", emptyMap())))
        assertEquals(Color(0x80112233), requireNotNull(parseMscsColor("#80112233", emptyMap())))
        assertEquals(Color.Transparent, requireNotNull(parseMscsColor("transparent", emptyMap())))
        assertEquals(Color(0xFF336699), requireNotNull(parseMscsColor("\$accent", mapOf("accent" to "#336699"))))
        assertEquals(Color(0xFF445566), requireNotNull(parseMscsColor("\$tone", mapOf("tone" to 0xFF445566L))))
        assertNull(parseMscsColor("not-a-color", emptyMap()))
        assertNull(parseMscsColor("\$missing", emptyMap()))
    }

    @Test fun 解析元素字段并跳过未知类型() {
        val layout = JSONObject()
            .put("elements", JSONArray()
                .put(JSONObject()
                    .put("id", "title")
                    .put("type", "title")
                    .put("anchor", "topCenter")
                    .put("relativeTo", "artwork")
                    .put("x", 0.5)
                    .put("y", 0.47)
                    .put("width", 0.84)
                    .put("visibleWhen", "showTitle"))
                .put(JSONObject().put("id", "bad").put("type", "unknown")))
        val parsed = parseMscsLayout(layout, mapOf("showTitle" to true))
        val element = parsed.elements.single()
        assertEquals("title", element.id)
        assertEquals(PlayerSharedElement.TITLE, mscsSharedElementOf(element.type))
        assertEquals("artwork", element.relativeTo)
        assertEquals(MscsAnchor.TOP_CENTER, element.anchor)
        assertEquals(0.84f, element.widthFraction ?: 0f, 0f)
        assertNull(element.heightFraction)
        assertNull(parsed.background)
    }

    @Test fun 可见性判定覆盖开关数值文案与缺省键() {
        assertTrue(mscsVisible(null, emptyMap()))
        assertTrue(mscsVisible("showCover", mapOf("showCover" to true)))
        assertFalse(mscsVisible("showCover", mapOf("showCover" to false)))
        assertFalse(mscsVisible("size", mapOf("size" to 0f)))
        assertTrue(mscsVisible("size", mapOf("size" to 18f)))
        assertFalse(mscsVisible("mode", mapOf("mode" to "off")))
        assertFalse(mscsVisible("mode", mapOf("mode" to "关闭")))
        assertTrue(mscsVisible("mode", mapOf("mode" to "圆角")))
        assertTrue(mscsVisible("missing", emptyMap()))
        assertFalse(mscsVisible("!showCover", mapOf("showCover" to true)))
        assertTrue(mscsVisible("!showCover", mapOf("showCover" to false)))
    }

    @Test fun 条件显示元素仅可见时登记共享目标且重复类型只包裹首个() {
        val elements = listOf(
            elementSpec("artwork", "artwork", visibleWhen = "showCover"),
            elementSpec("title", "title"),
            elementSpec("title2", "title"),
            elementSpec("artist", "artist", visibleWhen = "showArtist"),
            elementSpec("play", "playPause"),
        )
        val visible = mscsRenderElements(
            elements,
            mapOf("showCover" to true, "showArtist" to false),
        )
        assertEquals(listOf("artwork", "title", "title2", "play"), visible.map { it.spec.id })
        assertEquals(PlayerSharedElement.ARTWORK, visible[0].shared)
        assertEquals(PlayerSharedElement.TITLE, visible[1].shared)
        assertNull(visible[2].shared)
        assertEquals(PlayerSharedElement.PLAY_PAUSE, visible[3].shared)

        val hiddenCover = mscsRenderElements(elements, mapOf("showCover" to false, "showArtist" to true))
        assertEquals(listOf("title", "title2", "artist", "play"), hiddenCover.map { it.spec.id })
        assertEquals(PlayerSharedElement.ARTIST, hiddenCover.last { it.spec.id == "artist" }.shared)
    }

    @Test fun 渲染键对重复标识追加序号() {
        val keys = mscsElementKeys(mscsRenderElements(listOf(
            elementSpec("a", "title"),
            elementSpec("a", "title"),
            elementSpec("b", "artist"),
        ), emptyMap()))
        assertEquals(listOf("a", "a#1", "b"), keys)
    }

    @Test fun 花括号绑定与取反可见条件按设置值解析() {
        val layout = JSONObject()
            .put("elements", JSONArray().put(JSONObject()
                .put("id", "cover")
                .put("type", "artwork")
                .put("x", "\${coverSize}")
                .put("width", "\$coverSize")
                .put("opacity", true)
                .put("visibleWhen", "!\$showLyrics")))
        val parsed = parseMscsLayout(
            layout,
            mapOf("coverSize" to 0.6f, "showLyrics" to true),
        )
        val element = parsed.elements.single()
        assertEquals(0.6f, element.x, 0f)
        assertEquals(0.6f, element.widthFraction ?: 0f, 0f)
        assertEquals(1f, element.opacity, 0f)
        assertFalse(mscsVisible(element.visibleWhen, mapOf("showLyrics" to true)))
        assertTrue(mscsVisible(element.visibleWhen, mapOf("showLyrics" to false)))
    }

    @Test fun 颜色数值绑定支持无透明通道的RGB数值() {
        assertEquals(Color(0xFF112233), requireNotNull(parseMscsColor(0x112233, emptyMap())))
        assertEquals(Color(0xFF112233), requireNotNull(parseMscsColor("\$tone", mapOf("tone" to "0xFF112233"))))
    }

    @Test fun 颜色与背景类型缺省值安全回落() {
        val layout = JSONObject()
            .put("background", JSONObject().put("type", "unknown").put("color", "#010203"))
            .put("elements", JSONArray())
        val parsed = parseMscsLayout(layout, emptyMap())
        assertEquals(MscsBackgroundType.SOLID, parsed.background?.type)
        assertEquals(Color(0xFF010203), requireNotNull(parsed.background?.color))
        assertEquals(1f, parsed.background?.opacity ?: 0f, 0f)
        assertEquals(0f, parsed.background?.blurDp ?: 0f, 0f)
    }

    private fun elementSpec(id: String, type: String, visibleWhen: String? = null) = MscsElementSpec(
        id = id,
        type = type,
        anchor = MscsAnchor.CENTER,
        relativeTo = null,
        x = 0.5f,
        y = 0.5f,
        dxDp = 0f,
        dyDp = 0f,
        widthFraction = null,
        heightFraction = null,
        widthDp = null,
        heightDp = null,
        visibleWhen = visibleWhen,
    )
}

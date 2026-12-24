package com.musicone.playerstyle.market

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeMarketFilterTest {
    private fun theme(id: String, name: String, author: String, description: String, vararg forms: String) =
        MarketTheme(id, name, author, null, description, forms.toSet(), "a".repeat(64), "https://example.com/$id")

    private val themes = listOf(
        theme("vinyl", "MiMo", "小明", "黑胶唱机", "phonePortrait", "tabletLandscape"),
        theme("paper", "Claude Opus", "Anthropic", "一张纸", "phonePortrait"),
        theme("reverse", "Reverse", "小红", "反向横屏", "phoneLandscapeReverse"),
    )
    private val states = mapOf("vinyl" to MarketThemeState.INSTALLED, "paper" to MarketThemeState.UPDATE)

    private fun ids(query: String = "", form: String? = null, state: MarketThemeState? = null) =
        filterMarketThemes(themes, query, MarketFilter(form, state)) { states[it.id] ?: MarketThemeState.NOT_INSTALLED }.map { it.id }

    @Test fun `搜索名称、作者和简介，不分大小写，多个词都要命中`() {
        assertEquals(listOf("vinyl", "paper", "reverse"), ids("  "))
        assertEquals(listOf("paper"), ids("claude"))
        assertEquals(listOf("vinyl"), ids("黑胶"))
        assertEquals(listOf("paper"), ids(" opus  anthropic "))
        assertEquals(emptyList<String>(), ids("opus 黑胶"))
    }

    @Test fun `形态和状态可以叠加，反向横屏算手机横屏`() {
        assertEquals(listOf("vinyl", "paper"), ids(form = "phonePortrait"))
        assertEquals(listOf("reverse"), ids(form = "phoneLandscape"))
        assertEquals(listOf("paper"), ids(state = MarketThemeState.UPDATE))
        assertEquals(listOf("vinyl"), ids(form = "phonePortrait", state = MarketThemeState.INSTALLED))
        assertEquals(emptyList<String>(), ids("claude", state = MarketThemeState.INSTALLED))
    }
}

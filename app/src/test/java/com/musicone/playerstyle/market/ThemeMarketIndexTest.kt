package com.musicone.playerstyle.market

import com.musicone.MusicOneVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ThemeMarketIndexTest {
    private val sha = "a".repeat(64)
    private val version = MusicOneVersion.parse("0.4.3-可颂")

    private fun entry(id: String, extra: String = "") =
        """{"id":"$id","name":"主题 $id","author":"作者","sha256":"$sha","url":"themes/$id/package.mscs","forms":["phonePortrait","tabletLandscape"]$extra}"""

    private fun index(vararg entries: String, schema: Int = 1) = """{"schemaVersion":$schema,"themes":[${entries.joinToString(",")}]}"""

    @Test fun `解析字段、拼完整地址并忽略不认识的字段`() {
        val theme = parseThemeMarketIndex(index(entry("a.b", ""","github":"deepseek-ai","future":{"x":1}""")), version).single()
        assertEquals("a.b", theme.id)
        assertEquals("deepseek-ai", theme.github)
        assertEquals(setOf("phonePortrait", "tabletLandscape"), theme.forms)
        assertEquals(THEME_MARKET_ROOT + "themes/a.b/package.mscs", theme.url)
        assertEquals("https://github.com/deepseek-ai.png?size=96", theme.avatarUrl)
    }

    @Test fun `排序方向和缺失统计兼容旧索引`() {
        val rows = parseThemeMarketIndex(index(entry("a"), entry("b", ""","downloads":10,"updatedAt":"2026-12-20","releaseSha256":"$sha""""),
            entry("c", ""","downloads":2,"updatedAt":"2026-12-24","releaseSha256":"old"""")), version)
        assertEquals("https://github.com/HGODLK/MusicOne-Themes/releases/download/themes/b--$sha.mscs", rows[1].releaseUrl)
        assertNull(rows[2].releaseUrl)
        fun ids(field: MarketSort, desc: Boolean) = MarketOrder(field, desc).sorted(rows).map { it.id }.joinToString("")
        assertEquals("cba", ids(MarketSort.UPDATED, true))
        assertEquals("bca", ids(MarketSort.UPDATED, false))
        assertEquals("bca", ids(MarketSort.DOWNLOADS, true))
        assertEquals("cba", ids(MarketSort.DOWNLOADS, false))
        assertEquals("abc", ids(MarketSort.NAME, false))
        assertEquals("cba", ids(MarketSort.NAME, true))
    }

    @Test fun `格式不对的条目单独跳过，其余照常列出`() {
        val list = parseThemeMarketIndex(index(
            entry("ok"),
            entry("../bad"),
            """{"id":"nosha","name":"x","url":"themes/x/package.mscs","forms":["phonePortrait"]}""",
            entry("ok"),
            entry("home", ""","type":"home""""),
            entry("noform").replace(""""forms":["phonePortrait","tabletLandscape"]""", """"forms":["watch"]"""),
            entry("outside").replace("themes/outside/package.mscs", "https://evil.example/x.mscs"),
            entry("badgh", ""","github":"-bad-""""),
        ), version)
        assertEquals(listOf("ok", "badgh"), list.map { it.id })
        assertNull(list.last().github)
    }

    @Test fun `需要更高版本的主题不列出，索引格式更新时提示升级应用`() {
        val list = parseThemeMarketIndex(index(entry("old", ""","minAppVersion":"0.4.3""""),
            entry("new", ""","minAppVersion":"0.5.0"""")), version)
        assertEquals(listOf("old"), list.map { it.id })
        assertThrows(IllegalArgumentException::class.java) { parseThemeMarketIndex(index(schema = 2), version) }
    }

    @Test fun `包路径逐段编码，拒绝越出仓库的路径`() {
        assertEquals(THEME_MARKET_ROOT + "themes/%E4%B8%BB%20%E9%A2%98/package.mscs", themePackageUrl("themes/主 题/package.mscs"))
        listOf("", "/abs", "a/../b", "a//b", "https://x/y", "a\\b").forEach { assertNull(it, themePackageUrl(it)) }
    }

    @Test fun `只有从市场装的、哈希变了才提示更新`() {
        val theme = parseThemeMarketIndex(index(entry("t")), version).single()
        assertEquals(MarketThemeState.NOT_INSTALLED, marketThemeState(theme, emptySet(), sha))
        assertEquals(MarketThemeState.INSTALLED, marketThemeState(theme, setOf("t"), null))
        assertEquals(MarketThemeState.INSTALLED, marketThemeState(theme, setOf("t"), sha.uppercase()))
        assertEquals(MarketThemeState.UPDATE, marketThemeState(theme, setOf("t"), "b".repeat(64)))
    }
}

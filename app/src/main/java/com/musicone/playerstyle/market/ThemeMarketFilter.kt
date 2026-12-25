package com.musicone.playerstyle.market

import com.musicone.playerstyle.PlayerManagerForms
import com.musicone.playerstyle.playerFormLabel

/** 市场列表的本地筛选条件：[form]、[state] 为 null 表示不限。 */
internal data class MarketFilter(val form: String? = null, val state: MarketThemeState? = null) {
    val active get() = form != null || state != null
}

/** 可选的形态；反向横屏并入手机横屏，与详情里的形态图标一致。 */
internal val MarketFilterForms = PlayerManagerForms.filter { it != "phoneLandscapeReverse" }.map { it to playerFormLabel(it) }

internal val MarketThemeState.filterLabel: String get() = when (this) {
    MarketThemeState.NOT_INSTALLED -> "未安装"
    MarketThemeState.INSTALLED -> "已安装"
    MarketThemeState.UPDATE -> "有更新"
}

/** 按空格拆词，每个词都要出现在名称、作者或简介里，不分大小写；保持索引原有顺序。 */
internal fun filterMarketThemes(
    themes: List<MarketTheme>,
    query: String,
    filter: MarketFilter,
    stateOf: (MarketTheme) -> MarketThemeState,
): List<MarketTheme> {
    val words = query.split(Regex("\\s+")).filter(String::isNotEmpty)
    return themes.filter { theme ->
        val formMatches = when (filter.form) {
            null -> true
            "phoneLandscape" -> "phoneLandscape" in theme.forms || "phoneLandscapeReverse" in theme.forms
            else -> filter.form in theme.forms
        }
        formMatches && (filter.state == null || stateOf(theme) == filter.state) && words.all { word ->
            theme.name.contains(word, true) || theme.author.contains(word, true) || theme.description.contains(word, true)
        }
    }
}

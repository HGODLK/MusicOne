package com.musicone.playerstyle.market

import java.text.Collator
import java.util.Locale

internal enum class MarketSort(val label: String) {
    UPDATED("更新时间"), NAME("名称"), DOWNLOADS("下载量")
}

internal data class MarketOrder(val field: MarketSort = MarketSort.UPDATED, val descending: Boolean = true) {
    fun sorted(themes: List<MarketTheme>): List<MarketTheme> {
        val names = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply { strength = Collator.PRIMARY }
        fun <T : Comparable<T>> compare(a: T?, b: T?): Int = when {
            a == null -> if (b == null) 0 else 1
            b == null -> -1
            descending -> b.compareTo(a)
            else -> a.compareTo(b)
        }
        // 缺失统计始终排在末尾，同值保持仓库顺序。
        return themes.sortedWith { a, b ->
            when (field) {
                MarketSort.UPDATED -> compare(a.updatedAt, b.updatedAt)
                MarketSort.DOWNLOADS -> compare(a.downloads, b.downloads)
                MarketSort.NAME -> if (descending) names.compare(b.name, a.name) else names.compare(a.name, b.name)
            }
        }
    }
}

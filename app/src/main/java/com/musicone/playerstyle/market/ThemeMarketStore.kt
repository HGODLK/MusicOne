package com.musicone.playerstyle.market

import android.content.Context
import java.io.File

/**
 * 主题市场的本地记录：上次拉到的索引原文（断网时先显示），以及从市场安装的主题对应的包哈希（判断有无更新）。
 * 读写都很小，但会碰磁盘，不要在主线程调用索引相关方法。
 */
internal class ThemeMarketStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("theme_market", Context.MODE_PRIVATE)
    private val indexFile get() = File(app.filesDir, "theme-market/index.json")

    var order: MarketOrder
        get() = MarketOrder(MarketSort.entries.firstOrNull { it.name == prefs.getString("sort", null) }
            ?: MarketSort.UPDATED, prefs.getBoolean("descending", true))
        set(value) {
            prefs.edit().putString("sort", value.field.name).putBoolean("descending", value.descending).apply()
        }

    fun cachedIndex(): String? = indexFile.takeIf(File::isFile)?.readText()

    fun saveIndex(text: String) {
        val target = indexFile
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(target)) {
            target.delete()
            check(temp.renameTo(target)) { "无法保存主题索引" }
        }
    }

    fun recordedSha(id: String): String? = prefs.getString(KEY_PREFIX + id, null)

    fun record(id: String, sha256: String) { prefs.edit().putString(KEY_PREFIX + id, sha256).apply() }

    /** 删除播放器，或用别的来源覆盖同 id 播放器时调用，之后不再按市场版本提示更新。 */
    fun forget(id: String) { prefs.edit().remove(KEY_PREFIX + id).apply() }

    private companion object { const val KEY_PREFIX = "sha:" }
}

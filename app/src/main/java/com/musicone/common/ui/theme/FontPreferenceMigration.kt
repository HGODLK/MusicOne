package com.musicone

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.io.File
import org.json.JSONObject

/**
 * 内置宋体的版本里，字体设置的旧存值含义如下，没存过值的等同 default：
 * default = 界面更纱、歌词宋体，对应“MusicOne经典”；sans_serif = 全部更纱，对应“默认”。
 */
internal object FontPreferenceMigration {
    private const val DONE = "font_values_migrated"
    private const val FONT_MODE = "font_mode"

    fun appFontMode(stored: String?, usedBefore: Boolean): AppFontMode = when {
        stored == "default" || stored == null && usedBefore -> AppFontMode.CLASSIC
        else -> AppFontMode.fromStored(stored)
    }

    /** 返回改写后的自定义字体配置；不需要改写时返回 null。 */
    fun customFontConfig(raw: String?, usedBefore: Boolean): String? {
        val root = if (raw.isNullOrBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
        val stored = root.optString("fallback").takeIf { it.isNotEmpty() }
        val fallback = when {
            stored == "default" || stored == null && usedBefore -> CustomFontFallback.CLASSIC
            stored == "sans_serif" -> CustomFontFallback.DEFAULT
            else -> return null
        }
        return root.put("fallback", fallback.storedValue).toString()
    }

    /** 每份应用数据只迁移一次，要赶在读取任何字体设置之前。 */
    @Synchronized
    fun run(context: Context) {
        val app = context.applicationContext
        val experience = app.getSharedPreferences("experience", Context.MODE_PRIVATE)
        if (experience.getBoolean(DONE, false)) return
        val usedBefore = usedBefore(app)
        val custom = app.getSharedPreferences("custom_fonts", Context.MODE_PRIVATE)
        // 先写自定义字体再写完成标记，中途被杀时下次会重来，已经改过的值不受影响。
        customFontConfig(custom.getString(CustomFontStore.KEY_CONFIG, null), usedBefore)
            ?.let { custom.edit().putString(CustomFontStore.KEY_CONFIG, it).commit() }
        experience.edit().putString(FONT_MODE, appFontMode(experience.getString(FONT_MODE, null), usedBefore).storedValue)
            .putBoolean(DONE, true).apply()
    }

    /**
     * 这次启动之前就有应用数据，说明用过：覆盖更新和换机搬来数据都属于这种情况，全新安装和清过数据的则没有。
     * 本次启动里别的模块可能已经写了设置文件，所以只认进程启动之前的。
     */
    private fun usedBefore(app: Context): Boolean {
        if (File(app.noBackupFilesDir, BundledFontFiles.DIRECTORY).isDirectory) return true
        val startedAt = if (Build.VERSION.SDK_INT >= 24) {
            System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
        } else Long.MAX_VALUE
        return File(app.applicationInfo.dataDir, "shared_prefs").listFiles()
            ?.any { it.name.endsWith(".xml") && it.lastModified() < startedAt } == true
    }
}

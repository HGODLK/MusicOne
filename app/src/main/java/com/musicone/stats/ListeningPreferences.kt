package com.musicone.stats

import android.content.Context
import java.time.LocalDate

/** 统计相关的小开关：暂停记录、首次启动介绍是否已看过。 */
internal object ListeningPreferences {
    private const val NAME = "listening_stats"
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun paused(context: Context) = prefs(context).getBoolean("paused", false)
    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean("paused", value).apply()

    /**
     * 首次启动介绍只给全新安装看：第一次判断时，安装后从未更新过才算新装；结果记下来，之后不再变。
     * 老用户升级上来直接记为已看过，只能在“关于”里双击版本号重看。
     */
    fun needsOnboarding(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains("onboarding_done")) return !prefs.getBoolean("onboarding_done", true)
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val fresh = info != null && info.firstInstallTime == info.lastUpdateTime
        prefs.edit().putBoolean("onboarding_done", !fresh).apply()
        return fresh
    }

    /** 今年的新年祝福是否还没看过；不在元旦假期内时为空。 */
    fun pendingNewYear(context: Context, today: LocalDate = LocalDate.now()): Int? =
        newYearOf(today)?.takeIf { prefs(context).getInt("new_year_shown", 0) != it }
    fun finishNewYear(context: Context, year: Int) = prefs(context).edit().putInt("new_year_shown", year).apply()

    fun finishOnboarding(context: Context) = prefs(context).edit().putBoolean("onboarding_done", true).apply()
}

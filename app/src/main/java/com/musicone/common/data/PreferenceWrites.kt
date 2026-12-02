package com.musicone

import android.content.SharedPreferences
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * 后台线程上直接同步落盘；只有主线程调用时才用 apply()。
 * apply() 的待写任务会在服务收到 onStartCommand（Media3 换歌刷新通知时会触发）等时机被系统拉到主线程补写，
 * 实测换歌交接时主线程因此卡 43～60ms。
 */
internal fun SharedPreferences.Editor.saveOffMainThread() {
    if (Looper.myLooper() == Looper.getMainLooper()) apply() else commit()
}

/**
 * 整份大字符串（如缓存索引）的后台写入：只保留最新一份，在单独线程 commit，
 * 不占调用方的锁，也不进入会被主线程补写的 apply() 队列。
 */
internal class LatestPreferenceStringWriter(private val preferences: SharedPreferences, private val key: String) {
    private val pending = AtomicReference<String?>(null)

    fun write(value: String) {
        if (pending.getAndSet(value) == null) executor.execute {
            pending.getAndSet(null)?.let { preferences.edit().putString(key, it).commit() }
        }
    }

    private companion object {
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "MusicOnePrefsWriter").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
        }
    }
}

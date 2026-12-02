package com.musicone

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 断网时自然过渡取下一首：预取器断网即清空任务，已整首离线缓存的歌只能直接从磁盘缓存取。
 * 取档规则与普通切歌的缓存优先一致（OfflineMusicStore.resolve 只返回校验过的整首缓存）。
 * 联网时仍以预取器为准，这里不参与；未命中的歌短时间内不重复扫描缓存索引。
 * 整段在 IO 线程执行：首次调用要初始化缓存索引（读 SharedPreferences），放在主线程会在分析启动时掉帧。
 */
internal class AutoMixCachedNext(context: Context) {
    private val store by lazy { OfflineMusicStore(context.applicationContext) }
    @Volatile private var miss: Pair<String, Long>? = null

    suspend fun resolve(track: MusicTrack, preferred: AudioQuality): ResolvedPlayback? = withContext(Dispatchers.IO) {
        if (store.hasNetwork()) return@withContext null
        val now = SystemClock.elapsedRealtime()
        miss?.let { (id, at) -> if (id == track.id && now - at < MISS_RETRY_MS) return@withContext null }
        val resolved = store.resolve(track, preferred, allowOtherQuality = true)
        miss = if (resolved == null) track.id to now else null
        resolved
    }

    private companion object {
        const val MISS_RETRY_MS = 15_000L
    }
}

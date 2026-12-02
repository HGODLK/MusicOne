package com.musicone

import androidx.media3.common.MediaItem

/** 同一首卡住后最多升级恢复（停播、丢缓存、重新取源）几次，再卡就按播放失败处理。 */
internal const val STUCK_RECOVERY_LIMIT = 2

/** 和卡住检测共用日志标签，诊断日志里前后连着看。 */
internal const val STUCK_RECOVERY_TAG = "MusicOneStall"

/**
 * 播放卡住升级恢复的次数记账：同一首连续升级到上限就不再恢复；
 * 换成别的歌真正出声后清零，所以切走再切回这首会重新给机会。
 */
internal class PlaybackStuckRecovery(private val limit: Int = STUCK_RECOVERY_LIMIT) {
    private var trackId: String? = null
    private var count = 0

    /** 某首歌开始出声；是别的歌就清零。 */
    fun playing(id: String) {
        if (id != trackId) { trackId = null; count = 0 }
    }

    /** 这首还能不能再升级恢复一次；能就记上一次。 */
    fun mayRecover(id: String): Boolean {
        if (id != trackId) { trackId = id; count = 0 }
        if (count >= limit) return false
        count++
        return true
    }
}

/**
 * 卡住恢复时要丢弃的缓存键：只丢边播边存的在线缓存，本地文件、手动下载的离线歌曲和试听不动。
 * 取播放器当前条目上的缓存键，和实际读写的完全一致。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun stuckRecoveryCacheKey(track: MusicTrack, item: MediaItem?): String? {
    if (track.source == MusicSource.LOCAL || offlinePlaybackKey(track.previewUrl) != null) return null
    if (item == null || item.mediaId != track.id) return null
    return item.localConfiguration?.customCacheKey?.takeUnless { it.startsWith("uncached-trial:") }
}

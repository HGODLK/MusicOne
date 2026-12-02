package com.musicone

import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/** 在线歌曲的待播缓冲上限按整首歌放宽，播放器会一路读到文件末尾。 */
internal const val PLAYBACK_FULL_TRACK_BUFFER_MS = 20 * 60_000
/** 内存里待播数据的封顶上限；大堆设备（512MB 及以上）CD 音质 FLAC 约七八分钟以内可整首读完。 */
internal const val PLAYBACK_FULL_TRACK_BUFFER_BYTES = 64 * 1024 * 1024
private const val PLAYBACK_MIN_BUFFER_BYTES = 16 * 1024 * 1024

/**
 * 待播数据放在 Java 堆里，封顶按堆上限的八分之一取（16MB～64MB）：192MB 堆的设备（WSA、老设备）写死 64MB 会占掉三分之一，
 * 再叠加界面临时分配就会 OOM 闪退。装满后播放器暂停读取、播掉一些再接着读，听感不变，只是当前这首整首进磁盘缓存会晚一些。
 */
internal fun playbackBufferBytes(maxHeapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
    (maxHeapBytes / 8).coerceIn(PLAYBACK_MIN_BUFFER_BYTES.toLong(), PLAYBACK_FULL_TRACK_BUFFER_BYTES.toLong()).toInt()

/**
 * 当前播放倾向一次缓存整首：读到文件末尾后磁盘缓存就是完整文件，换音质、断网续播和后续的自然过渡分析都不必再等网络。
 * 不能另起写入器去补：播放器的读取连接在缓冲暂停时仍持有同一段缓存的写锁，写入器会一直等到这首播完。
 * 起播门槛沿用默认值，起播速度不变；本地文件（file/content 等）按默认本地参数，不整首读进内存。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun playbackLoadControl(): LoadControl = DefaultLoadControl.Builder()
    .setBufferDurationsMsForStreaming(
        DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
        PLAYBACK_FULL_TRACK_BUFFER_MS,
        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    )
    .setTargetBufferBytes(playbackBufferBytes())
    .build()

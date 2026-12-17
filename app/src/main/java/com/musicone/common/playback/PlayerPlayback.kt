package com.musicone

import kotlinx.coroutines.flow.StateFlow

/**
 * 播放页组件从播放器读什么、能请求什么，全部在这里。
 * 真页面由 [MusicPlaybackRuntime] 提供；不显示在屏幕上的渲染用固定数据，请求类方法什么都不做。
 */
abstract class PlayerPlayback internal constructor() {
    abstract val state: StateFlow<MusicOneUiState>
    internal abstract val playbackProgress: StateFlow<PlaybackProgressSnapshot>
    internal abstract val playbackActivity: StateFlow<PlaybackActivity>
    internal abstract val seekPreview: PlayerSeekPreview
    internal abstract val mediaVolume: MediaVolumeController
    internal abstract val rapidTrackSwitch: RapidTrackSwitch

    /** 自然过渡期间还要保留的上一首歌词；没有过渡时为空。 */
    internal abstract fun autoMixHeldLyricPlan(): AutoMixPlan?
    /** 下一首及它已缓存的歌词，用来提前排版；没有缓存时为空。 */
    internal abstract suspend fun upcomingTrackWithCachedLyrics(): MusicTrack?
    internal abstract fun previewSwipeFrom(anchor: MusicTrack, next: Boolean): MusicTrack?
    internal abstract fun requestSwipeTrack(track: MusicTrack, next: Boolean)
    internal abstract fun seekToForTrack(trackId: String, fraction: Float, commitRevision: Long? = null): Boolean
    abstract fun seekTo(fraction: Float)
    abstract fun playTrack(track: MusicTrack)
    abstract fun retryLyrics()
    abstract fun ensureQualityOptions()
}

package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

internal data class ArtworkBlendSnapshot(
    val frame: PlayerArtworkFrame,
    val opacity: Float,
)

/** 保存迷你播放器当前可见展示状态与混合比例，供展开时直接接续同一份封面。 */
internal object PlayerOpeningArtworkHandoff {
    data class Entry(
        val source: MusicSource,
        val id: String,
        val identity: ArtworkIdentity,
        val frame: PlayerArtworkFrame,
        val blends: List<ArtworkBlendSnapshot>? = null,
    )

    var displayed by mutableStateOf<Entry?>(null)
        private set

    fun offer(track: MusicTrack, frame: PlayerArtworkFrame, blends: List<ArtworkBlendSnapshot>? = null) {
        val identity = track.artworkIdentity()
        // 仅登记与当前歌曲封面身份一致的帧，防止切歌加载期间把上一首封面错挂到新歌名下
        if (frame.identity != identity) return
        displayed = Entry(track.source, track.id, identity, frame, blends)
    }

    fun handoffFor(track: MusicTrack): Entry? = displayed?.takeIf {
        it.source == track.source && it.id == track.id && it.identity == track.artworkIdentity()
    }

    fun frameFor(track: MusicTrack): PlayerArtworkFrame? = handoffFor(track)?.frame
}

/** 展开期间优先沿用迷你播放器已画出的封面，其余切歌仍走原有渐变。 */
@Composable
internal fun rememberPlayerOpeningArtwork(playingTrack: MusicTrack, motion: PageMotion): PlayerArtworkFrame {
    // 自然过渡期间封面提前以下一首为目标，渐变进度由 ReadyArtworkCrossfade 跟随过渡时钟。
    val track = autoMixArtworkTrack(playingTrack)
    val loaded by rememberPlayerArtwork(track)
    val identity = track.artworkIdentity()
    val opening = motion.wantsOpen &&
        (motion.phase == MotionPhase.PREPARING || motion.phase == MotionPhase.MOVING)
    val offered = PlayerOpeningArtworkHandoff.frameFor(track)?.takeIf { it.identity == identity }
    var retained by remember(track.source, track.id, identity) { mutableStateOf<PlayerArtworkFrame?>(null) }
    if (opening && offered != null) SideEffect { retained = offered }
    return when {
        // 目标真封面已就绪时始终优先使用，避免 retained 锁死旧帧或占位图
        loaded.identity == identity && loaded.bitmap != null -> loaded
        opening && offered != null -> offered
        retained != null -> retained!!
        else -> loaded
    }
}

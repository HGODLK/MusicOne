package com.musicone.sourceintegration

import com.musicone.playerpage.PlayerPageTimeline
import com.musicone.*

internal fun sourcePlayerSeekMatches(trackId: String, generation: Long,
    currentTrackId: String?, progress: PlaybackProgressSnapshot): Boolean =
    trackId.isNotBlank() && trackId == currentTrackId && trackId == progress.trackId && generation == progress.generation

internal fun sourcePlayerTimeline(state: MusicOneUiState, progress: PlaybackProgressSnapshot,
    activity: PlaybackActivity): PlayerPageTimeline {
    val track = state.currentTrack
    val matches = track != null && progress.trackId == track.id
    return PlayerPageTimeline(track?.id.orEmpty(), if (matches) progress.positionMs else 0L,
        track?.durationMs ?: 0L, progress.generation,
        matches && activity.trackId == track?.id && activity.advancing)
}

internal fun sourcePlayerQualityOptions(state: MusicOneUiState): List<AudioQuality> =
    visiblePlayerQualities(state.availableQualities)

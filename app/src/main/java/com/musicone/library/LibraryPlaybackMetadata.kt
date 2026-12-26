package com.musicone

/** 把音乐库里改过的资料同步到当前歌曲和队列；没有变化时返回原状态，不触发队列刷新。 */
internal fun MusicOneUiState.withLibraryMetadata(saved: Map<String, MusicTrack>): MusicOneUiState {
    val current = currentTrack?.withLibraryMetadata(saved)
    var changed = false
    val updated = queue.map { track -> track.withLibraryMetadata(saved).also { if (it !== track) changed = true } }
    if (current === currentTrack && !changed) return this
    return copy(currentTrack = current, queue = if (changed) updated else queue)
}

private fun MusicTrack.withLibraryMetadata(saved: Map<String, MusicTrack>): MusicTrack {
    val latest = saved[id] ?: return this
    if (title == latest.title && artists == latest.artists && album == latest.album && artworkUrl == latest.artworkUrl &&
        artworkStart == latest.artworkStart && artworkEnd == latest.artworkEnd && artworkMark == latest.artworkMark &&
        localUri == latest.localUri && playable == latest.playable && unavailableReason == latest.unavailableReason) return this
    return copy(
        title = latest.title, artists = latest.artists, album = latest.album, artworkUrl = latest.artworkUrl,
        artworkStart = latest.artworkStart, artworkEnd = latest.artworkEnd, artworkMark = latest.artworkMark,
        localUri = latest.localUri, playable = latest.playable, unavailableReason = latest.unavailableReason,
    )
}

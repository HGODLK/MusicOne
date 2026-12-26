package com.musicone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** 添加歌曲和退出页面时的延迟移除共用这个写入器，真正提交时会再核对一次权限和歌曲信息。 */
internal class PlaylistSongWriter(private val preferences: PlatformPreferences, private val library: MusicLibraryStore) {
    private val online = PlatformPlaylistSongRepository(preferences.applicationContext)

    suspend fun change(target: MusicPlaylist, song: MusicTrack, add: Boolean,
        session: PlatformSession = preferences.readSession(target.source)) {
        if (target.isManagedLibrary) {
            changeLibrary(target, listOf(song), add)
        } else {
            checkSession(target, session)
            withContext(Dispatchers.IO) {
                online.change(session, online.target(session, target.id), song, add)
            }
            checkSession(target, session)
        }
    }

    suspend fun changeAll(target: MusicPlaylist, songs: List<MusicTrack>, add: Boolean, session: PlatformSession) {
        if (target.isManagedLibrary) changeLibrary(target, songs, add)
        else {
            checkSession(target, session)
            withContext(Dispatchers.IO) { online.changeBatch(session, online.target(session, target.id), songs, add) }
            checkSession(target, session)
        }
    }

    /** 本地歌单整批一次提交；移除时按歌曲的全部身份匹配，只扫一遍歌单。 */
    private suspend fun changeLibrary(target: MusicPlaylist, songs: List<MusicTrack>, add: Boolean) {
        val current = library.state.value.manualAdditionTargets().firstOrNull { it.id == target.id }
            ?: error("此歌单不支持手动修改")
        if (add) library.addTracks(current.id, songs)
        else {
            val identities = songs.flatMapTo(hashSetOf(), ::playlistTrackIdentities)
            val removed = current.tracks.filter { playlistTrackIdentities(it).any(identities::contains) }.map { it.id }
            if (removed.isNotEmpty()) library.removeTracks(current.id, removed)
        }
    }

    private fun checkSession(target: MusicPlaylist, session: PlatformSession) {
        if (preferences.readSession(target.source).account?.userId != session.account?.userId) throw CancellationException("账号已切换")
    }
}

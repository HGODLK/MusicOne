package com.musicone

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class PlaylistRemovalBatch(val playlist: MusicPlaylist, val session: PlatformSession) {
    val pending = DeferredRemovals<MusicTrack>(MusicTrack::id)
    var writing by mutableStateOf(emptySet<String>())
    var flushAgain = false
    val ids: Set<String> get() = pending.ids + writing
    fun set(track: MusicTrack, remove: Boolean) {
        if (track.id in writing) return
        if (remove) pending.stage(track) else pending.undo(track.id)
    }
}

internal data class PlaylistRemovalActions(
    val playlistId: String = "",
    val ids: Set<String> = emptySet(),
    val set: (MusicTrack, Boolean) -> Unit = { _, _ -> },
)
internal val LocalPlaylistRemovals = staticCompositionLocalOf { PlaylistRemovalActions() }

/** 用 ViewModel 承接离开页面时的延迟删除提交，关菜单或退多选时不会提前触发。 */
internal class PlaylistRemovalViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = PlatformPreferences(application)
    private val library = MusicLibraryStore.get(application)
    private val writer = PlaylistSongWriter(preferences, library)
    private val batches = mutableMapOf<Pair<String, String>, PlaylistRemovalBatch>()

    fun batch(playlist: MusicPlaylist): PlaylistRemovalBatch {
        val session = preferences.readSession(playlist.source)
        val credential = if (playlist.isManagedLibrary) "" else session.credential
        return batches.getOrPut(playlist.id to credential) { PlaylistRemovalBatch(playlist, session) }
    }

    fun flush(batch: PlaylistRemovalBatch, onChanged: (MusicPlaylist) -> Unit, onError: (String) -> Unit) {
        if (batch.writing.isNotEmpty()) { batch.flushAgain = true; return }
        viewModelScope.launch {
            val result = commitPlaylistRemovals(batch) { songs -> writer.changeAll(batch.playlist, songs, false, batch.session) }
            result.error?.let(onError)
            if (result.completed.isNotEmpty()) onChanged(batch.playlist)
            if (batch.flushAgain) {
                batch.flushAgain = false
                flush(batch, onChanged, onError)
            }
        }
    }
}

internal data class PlaylistRemovalResult(val completed: Set<String>, val error: String? = null)

/** 本地和在线歌单都整批提交一次，成功后才算移除，失败则整批保留。 */
internal suspend fun commitPlaylistRemovals(batch: PlaylistRemovalBatch,
    writeAll: suspend (List<MusicTrack>) -> Unit): PlaylistRemovalResult {
    if (batch.writing.isNotEmpty()) return PlaylistRemovalResult(emptySet())
    val songs = batch.pending.drain()
    if (songs.isEmpty()) return PlaylistRemovalResult(emptySet())
    batch.writing = songs.mapTo(hashSetOf(), MusicTrack::id)
    try {
        writeAll(songs)
        return PlaylistRemovalResult(songs.mapTo(linkedSetOf(), MusicTrack::id))
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { return PlaylistRemovalResult(emptySet(), "移除失败，歌曲已保留：${error.asUserMessage()}") }
    finally { batch.writing = emptySet() }
}

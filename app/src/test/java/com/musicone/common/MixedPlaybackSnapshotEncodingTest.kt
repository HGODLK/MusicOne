package com.musicone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MixedPlaybackSnapshotEncodingTest {
    @Test fun explicitlyEmptyQueueReplacesTheOldSnapshotInsteadOfRevivingItOnRestore() {
        val song = MusicTrack("qq-1", MusicSource.QQ, "歌曲", "", "", 0, 0, 0, "", "")
        val playing = MusicOneUiState(currentTrack = song, queue = listOf(song))
        val encoding = MixedPlaybackSnapshotEncoding()
        assertNotNull(encoding.contentIfChanged(playing))
        val empty = encoding.contentIfChanged(MusicOneUiState())!!.snapshot()
        assertEquals(1, empty.getInt("version"))
        assertTrue(empty.isNull("current"))
        assertEquals(0, empty.getJSONArray("queue").length())
        assertNull(encoding.contentIfChanged(MusicOneUiState()))
        assertNotNull(encoding.contentIfChanged(playing))
    }

    @Test fun largeMixedQueueIsCompleteAndProgressUpdatesReuseItsEncoding() {
        val tracks = (0 until 2_501).map {
            MusicTrack("track-$it", if (it % 2 == 0) MusicSource.LOCAL else MusicSource.QQ,
                "歌曲$it", "", "", 0, 0, 0, "", "")
        }
        val state = MusicOneUiState(currentTrack = tracks[1_500], queue = tracks,
            queueOrder = PlaybackQueueOrder(tracks.map { it.id }))
        val encoding = MixedPlaybackSnapshotEncoding()
        val first = encoding.contentIfChanged(state)!!.snapshot()
        assertEquals(2_501, first.getJSONArray("queue").length())
        assertEquals(2_501, first.getJSONArray("order").length())
        repeat(100) { assertNull(encoding.contentIfChanged(state.copy(isPlaying = it % 2 == 0))) }
        val next = state.copy(currentTrack = tracks[1_501])
        assertEquals(tracks[1_501].id, encoding.contentIfChanged(next)!!.snapshot().getString("current"))
    }

    @Test fun metadataAndModeChangesStillProduceANewSnapshot() {
        val song = MusicTrack("qq-1", MusicSource.QQ, "歌曲", "", "", 0, 0, 0, "", "")
        val state = MusicOneUiState(currentTrack = song, queue = listOf(song))
        val encoding = MixedPlaybackSnapshotEncoding()
        encoding.contentIfChanged(state)
        assertNotNull(encoding.contentIfChanged(state.copy(shuffle = true)))
        assertNotNull(encoding.contentIfChanged(state.copy(queue = listOf(song.copy(title = "已补全"))))!!.queue)
    }

    @Test fun switchingTracksRewritesOnlyTheSmallStateAndUnsavedFieldsDoNotRewriteTheQueue() {
        val songs = (0 until 3).map { MusicTrack("qq-$it", MusicSource.QQ, "歌曲$it", "", "", 0, 0, 0, "", "") }
        val state = MusicOneUiState(currentTrack = songs[0], queue = songs)
        val encoding = MixedPlaybackSnapshotEncoding()
        assertEquals(3, encoding.contentIfChanged(state)!!.queue!!.size)
        // 歌词和试听地址不落盘，回填它们不应触发整份队列重写
        val lyricsLoaded = state.copy(queue = songs.map { it.copy(lyrics = listOf(TimedLyric(0, "歌词")), previewUrl = "https://a/b") })
        assertNull(encoding.contentIfChanged(lyricsLoaded))
        val switched = encoding.contentIfChanged(lyricsLoaded.copy(currentTrack = songs[1]))!!
        assertNull(switched.queue)
        assertEquals("qq-1", switched.state.getString("current"))
        encoding.invalidate()
        assertNotNull(encoding.contentIfChanged(lyricsLoaded.copy(currentTrack = songs[1]))!!.queue)
    }
}

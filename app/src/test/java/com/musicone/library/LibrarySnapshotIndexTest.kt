package com.musicone

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class LibrarySnapshotIndexTest {
    private fun song(id: String, title: String = id, source: MusicSource = MusicSource.QQ) =
        MusicTrack(id, source, title, "", "", 0, 0, 0, "", "")

    /** 模拟数据库，并统计读取次数。 */
    private class FakeRows : LibraryRows {
        val songs = linkedMapOf<String, LibrarySongRow>()
        val lists = mutableListOf<LibraryPlaylistRow>()
        val members = hashMapOf<String, MutableList<LibraryMemberRow>>()
        var nextRow = 1L
        var fullReads = 0
        val songReads = mutableListOf<String>()
        val memberReads = mutableListOf<String>()
        var failMembers = false

        fun put(track: MusicTrack) { songs[track.id] = LibrarySongRow(songs[track.id]?.rowId ?: nextRow++, track) }
        fun list(id: String, title: String = id) { lists += LibraryPlaylistRow(id, title, null); members[id] = mutableListOf() }

        override fun songs(ids: Collection<String>?): List<LibrarySongRow> {
            if (ids == null) fullReads++ else songReads += ids
            // 每次都返回新对象，与真实数据库重新解析一致。
            return songs.values.filter { ids == null || it.track.id in ids }.sortedBy { it.rowId }.map { it.copy(track = it.track.copy()) }
        }
        override fun playlists() = lists.toList()
        override fun members(playlistId: String, chronological: Boolean): List<LibraryMemberRow> {
            if (failMembers) error("读取失败")
            memberReads += playlistId
            val rows = members.getValue(playlistId).toList()
            return if (chronological) rows.sortedByDescending { it.addedAt } else rows
        }
        override fun folders() = emptyList<LibraryFolder>()
    }

    private fun change(songs: List<String> = emptyList(), vararg members: String) =
        LibraryChange().apply { this.songs += songs; this.members += members }

    @Test fun incrementalUpdatesAlwaysMatchFullReload() {
        val random = Random(20261226)
        val rows = FakeRows().apply { list(UNIFIED_PLAYLIST_ID); list(PHONE_STORAGE_PLAYLIST_ID); list("library-a"); list("library-b") }
        val index = LibrarySnapshotIndex()
        index.update(rows, LibraryChange(), 0)
        var clock = 1L
        repeat(1_500) { step ->
            val target = rows.lists.filter { it.id != PHONE_STORAGE_PLAYLIST_ID }.random(random).id
            val id = "s${random.nextInt(60)}"
            val change = when (random.nextInt(8)) {
                0, 1, 2 -> {
                    if (id !in rows.songs) rows.put(song(id, source = if (random.nextBoolean()) MusicSource.LOCAL else MusicSource.QQ))
                    if (rows.members.getValue(target).none { it.songId == id }) rows.members.getValue(target) += LibraryMemberRow(id, clock++)
                    change(listOf(id), target)
                }
                3 -> { rows.members.getValue(target).removeAll { it.songId == id }; change(members = arrayOf(target)) }
                4 -> { rows.songs[id]?.let { rows.put(it.track.copy(title = "改名$step")) }; change(listOf(id)) }
                5 -> { rows.songs.remove(id); rows.members.values.forEach { list -> list.removeAll { it.songId == id } }
                    change(listOf(id), *rows.lists.map { it.id }.toTypedArray()) }
                6 -> { rows.lists.shuffle(random); change() }
                else -> {
                    val at = rows.lists.indexOfFirst { it.id == target }
                    val old = rows.lists[at]
                    rows.lists[at] = if (target == "library-b" && random.nextBoolean())
                        old.copy(subscription = if (old.subscription == null) LibrarySubscription(target, 1, "u", false) else null)
                        else old.copy(title = "歌单$step")
                    change()
                }
            }
            val actual = index.update(rows, change, step.toLong())
            val fresh = LibrarySnapshotIndex()
            assertEquals("第 $step 步", fresh.update(rows, LibraryChange.everything(), step.toLong()), actual)
            assertEquals("第 $step 步", fresh.primaryMembers, index.primaryMembers)
        }
    }

    @Test fun addingOneSongReadsOnlyThatSongAndKeepsOtherPlaylists() {
        val rows = FakeRows().apply {
            list(UNIFIED_PLAYLIST_ID); list("library-a")
            repeat(1_000) { put(song("s$it")); members.getValue("library-a") += LibraryMemberRow("s$it", it.toLong()) }
        }
        val index = LibrarySnapshotIndex()
        val before = index.update(rows, LibraryChange(), 0)
        rows.memberReads.clear()
        rows.put(song("new")); rows.members.getValue(UNIFIED_PLAYLIST_ID) += LibraryMemberRow("new", 5)
        val after = index.update(rows, change(listOf("new"), UNIFIED_PLAYLIST_ID), 0)
        assertEquals(1, rows.fullReads)
        assertEquals(listOf("new"), rows.songReads)
        assertEquals(listOf(UNIFIED_PLAYLIST_ID), rows.memberReads)
        assertSame(before.playlists[1], after.playlists[1])
        assertEquals(listOf("new"), after.unified.tracks.map { it.id })
    }

    @Test fun lyricOnlyChangeKeepsTracksPlaylistsAndCacheOrder() {
        val rows = FakeRows().apply { list(UNIFIED_PLAYLIST_ID); put(song("a")); members.getValue(UNIFIED_PLAYLIST_ID) += LibraryMemberRow("a", 1) }
        val index = LibrarySnapshotIndex()
        val before = index.update(rows, LibraryChange(), 0)
        val order = index.primaryMembers
        val after = index.update(rows, LibraryChange(), 1)
        assertSame(before.tracks, after.tracks)
        assertSame(before.playlists[0], after.playlists[0])
        assertSame(order, index.primaryMembers)
        assertEquals(1, after.lyricRevision)
    }

    @Test fun failedReadKeepsPreviousStateAndCanRetry() {
        val rows = FakeRows().apply { list(UNIFIED_PLAYLIST_ID) }
        val index = LibrarySnapshotIndex()
        index.update(rows, LibraryChange(), 0)
        rows.put(song("a")); rows.members.getValue(UNIFIED_PLAYLIST_ID) += LibraryMemberRow("a", 1)
        val change = change(listOf("a"), UNIFIED_PLAYLIST_ID)
        rows.failMembers = true
        assertThrows(IllegalStateException::class.java) { index.update(rows, change, 0) }
        rows.failMembers = false
        assertEquals(listOf("a"), index.update(rows, change, 0).unified.tracks.map { it.id })
    }

    @Test fun primaryOrderKeepsBatchSequenceAndSkipsUnreadableSongs() {
        val members = listOf(LibraryMemberRow("a", 2), LibraryMemberRow("bad", 2), LibraryMemberRow("b", 2), LibraryMemberRow("c", 1))
        val order = primaryCacheOrder(members) { if (it == "bad") null else song(it) }
        assertEquals(listOf(2_000_000L, 1_999_999L, 1_000_000L), order.map { it.second })
    }

    @Test fun libraryMetadataOnlyReplacesQueueWhenSomethingChanged() {
        val a = song("a"); val b = song("b")
        val state = MusicOneUiState(currentTrack = a, queue = listOf(a, b))
        assertSame(state, state.withLibraryMetadata(mapOf("a" to a.copy(), "其他" to song("其他"))))
        val updated = state.withLibraryMetadata(mapOf("b" to b.copy(title = "新名")))
        assertSame(a, updated.currentTrack)
        assertEquals(listOf("a", "新名"), updated.queue.map { it.title })
    }
}

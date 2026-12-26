package com.musicone

/** 一次写入影响了哪些内容；歌单标题、顺序、订阅和目录每次都会重读，不用登记。说不清范围的写入用 [everything]。 */
internal class LibraryChange private constructor(full: Boolean) {
    constructor() : this(false)

    var full = full
        private set
    val songs = linkedSetOf<String>()
    /** 成员有增减或换序的歌单。 */
    val members = linkedSetOf<String>()

    fun merge(other: LibraryChange) {
        full = full || other.full
        songs += other.songs
        members += other.members
    }

    companion object { fun everything() = LibraryChange(true) }
}

internal data class LibrarySongRow(val rowId: Long, val track: MusicTrack)
internal data class LibraryMemberRow(val songId: String, val addedAt: Long)
internal data class LibraryPlaylistRow(val id: String, val title: String, val subscription: LibrarySubscription?)

/** 快照需要的读取操作；与数据库实现分开，便于核对局部更新和全量重读的结果。 */
internal interface LibraryRows {
    /** 按入库先后返回；[ids] 为空表示全部歌曲。 */
    fun songs(ids: Collection<String>?): List<LibrarySongRow>
    fun playlists(): List<LibraryPlaylistRow>
    /** 不含隐藏成员；[chronological] 为真时新添加的在前。 */
    fun members(playlistId: String, chronological: Boolean): List<LibraryMemberRow>
    fun folders(): List<LibraryFolder>
}

/**
 * 保留已解析的歌曲和歌单成员，每次只重读受影响的部分，没变的歌曲和歌单沿用原对象。
 * 自身不加锁，只能在音乐库的写入锁内使用；读取中途失败时保持原状，下次可以重试。
 */
internal class LibrarySnapshotIndex {
    private class Entry(val row: LibraryPlaylistRow, val members: List<LibraryMemberRow>, val playlist: MusicPlaylist)

    private var songs = linkedMapOf<String, LibrarySongRow>()
    private var entries = linkedMapOf<String, Entry>()
    private var snapshot: LibrarySnapshot? = null
    val loaded get() = snapshot != null

    /** 综合歌单的缓存保护顺序；内容没变时保持同一个列表对象。 */
    var primaryMembers: List<Pair<String, Long>> = emptyList()
        private set

    fun update(rows: LibraryRows, change: LibraryChange, lyricRevision: Long): LibrarySnapshot {
        val previous = snapshot
        val full = change.full || previous == null
        val nextSongs = when {
            full -> rows.songs(null).associateByTo(linkedMapOf()) { it.track.id }
            change.songs.isEmpty() -> songs
            else -> updatedSongs(rows, change.songs)
        }
        val changed = when {
            nextSongs === songs -> emptySet()
            full -> (songs.keys + nextSongs.keys).filterTo(hashSetOf()) { songs[it] != nextSongs[it] }
            else -> change.songs.filterTo(hashSetOf()) { songs[it] != nextSongs[it] }
        }
        // 全量重读时，内容相同的歌曲也沿用旧对象，后面的比较和界面刷新才能快速跳过。
        if (full) nextSongs.keys.forEach { id -> if (id !in changed) nextSongs[id] = songs.getValue(id) }
        val localChanged = changed.any { (nextSongs[it] ?: songs[it])?.track?.source == MusicSource.LOCAL || songs[it]?.track?.source == MusicSource.LOCAL }

        val nextEntries = linkedMapOf<String, Entry>()
        rows.playlists().forEach { row ->
            val old = entries[row.id]
            val mirror = row.id == PHONE_STORAGE_PLAYLIST_ID
            val chronological = row.subscription == null
            val members = when {
                mirror -> emptyList()
                full || old == null || row.id in change.members || (old.row.subscription == null) != chronological ->
                    rows.members(row.id, chronological)
                else -> old.members
            }
            val reusable = old != null && old.row.title == row.title && old.members == members &&
                if (mirror) !localChanged else changed.isEmpty() || members.none { it.songId in changed }
            nextEntries[row.id] = if (reusable) Entry(row, old!!.members, old.playlist) else {
                val tracks = if (mirror) nextSongs.values.map { it.track }.filter { it.source == MusicSource.LOCAL }
                    else members.mapNotNull { nextSongs[it.songId]?.track }
                Entry(row, members, libraryPlaylist(row.id, row.title, tracks))
            }
        }

        val result = LibrarySnapshot(
            if (previous != null && changed.isEmpty()) previous.tracks else nextSongs.values.map { it.track },
            nextEntries.values.map { it.playlist }, rows.folders(), nextEntries.values.mapNotNull { it.row.subscription }, lyricRevision,
        )
        val unified = nextEntries[UNIFIED_PLAYLIST_ID]
        if (unified?.playlist !== entries[UNIFIED_PLAYLIST_ID]?.playlist) {
            primaryMembers = primaryCacheOrder(unified?.members.orEmpty()) { nextSongs[it]?.track }
        }
        songs = nextSongs
        entries = nextEntries
        snapshot = result
        return result
    }

    private fun updatedSongs(rows: LibraryRows, ids: Set<String>): LinkedHashMap<String, LibrarySongRow> {
        val found = rows.songs(ids).associateBy { it.track.id }
        val next = LinkedHashMap(songs)
        var ordered = true
        var last = songs.values.lastOrNull()?.rowId ?: Long.MIN_VALUE
        ids.forEach { if (it !in found) next.remove(it) }
        found.values.forEach { row ->
            val old = next.put(row.track.id, row)
            if (old == null) { ordered = ordered && row.rowId > last; last = maxOf(last, row.rowId) }
            else if (old.rowId != row.rowId) ordered = false
        }
        return if (ordered) next else next.values.sortedBy { it.rowId }.associateByTo(linkedMapOf()) { it.track.id }
    }
}

/** 同一批加入的歌曲时间相同，再按批内顺序错开，保证缓存保护先后稳定。 */
internal fun primaryCacheOrder(members: List<LibraryMemberRow>, track: (String) -> MusicTrack?): List<Pair<String, Long>> = buildList {
    var timestamp = -1L
    var withinBatch = 0L
    members.forEach { member ->
        if (timestamp != member.addedAt) { timestamp = member.addedAt; withinBatch = 0 }
        track(member.songId)?.let { add(it.cacheIdentity() to (member.addedAt * 1_000_000 - withinBatch++)) }
    }
}

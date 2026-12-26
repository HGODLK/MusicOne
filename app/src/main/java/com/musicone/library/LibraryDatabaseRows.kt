package com.musicone

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/** 从音乐库数据库读取快照所需的行。 */
internal class LibraryDatabaseRows(private val db: SQLiteDatabase) : LibraryRows {
    override fun songs(ids: Collection<String>?): List<LibrarySongRow> = if (ids == null) {
        db.rawQuery("SELECT rowid AS song_row,* FROM songs ORDER BY rowid", null).use { it.songRows() }
    } else ids.chunked(QUERY_BATCH).flatMap { batch ->
        // 单条语句的参数个数有限，分批查询。
        db.rawQuery("SELECT rowid AS song_row,* FROM songs WHERE id IN (${batch.joinToString(",") { "?" }})", batch.toTypedArray())
            .use { it.songRows() }
    }.sortedBy { it.rowId }

    override fun playlists(): List<LibraryPlaylistRow> = db.rawQuery("SELECT * FROM playlists ORDER BY position,rowid", null).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val id = rows.text("id")
                val subscribed = !rows.isNull(rows.getColumnIndexOrThrow("source_id")) || !rows.isNull(rows.getColumnIndexOrThrow("remote_folder"))
                add(LibraryPlaylistRow(id, rows.text("title"), if (!subscribed) null else LibrarySubscription(
                    id, rows.number("remote_folder"), rows.text("owner"), rows.number("manual_order") != 0L,
                    rows.text("source_id"), rows.text("source_account"), rows.text("source_collection"), rows.number("source_revision"),
                )))
            }
        }
    }

    override fun members(playlistId: String, chronological: Boolean): List<LibraryMemberRow> {
        val order = if (chronological) "added_at DESC,position,rowid" else "position,rowid"
        return db.rawQuery("SELECT song_id,added_at FROM members WHERE playlist_id=? AND hidden=0 ORDER BY $order", arrayOf(playlistId)).use { rows ->
            buildList { while (rows.moveToNext()) add(LibraryMemberRow(rows.getString(0), rows.getLong(1))) }
        }
    }

    override fun folders(): List<LibraryFolder> = db.rawQuery("SELECT * FROM folders ORDER BY rowid", null).use { rows ->
        buildList { while (rows.moveToNext()) add(LibraryFolder(rows.text("id"), rows.text("uri"), rows.text("title"), rows.number("copy_files") != 0L)) }
    }

    private fun Cursor.songRows(): List<LibrarySongRow> = buildList {
        while (moveToNext()) song()?.let { add(LibrarySongRow(number("song_row"), it)) }
    }

    private companion object { const val QUERY_BATCH = 500 }
}

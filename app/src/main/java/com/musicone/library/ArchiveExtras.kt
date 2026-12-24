package com.musicone

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import com.musicone.playerstyle.MscsArchive
import com.musicone.playerstyle.MscsStore
import com.musicone.stats.ListeningStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal data class ArchiveOptions(
    val audio: Boolean = false,
    val listening: Boolean = false,
    val players: Boolean = false,
    val direct: Boolean = true,
)

internal suspend fun ZipOutputStream.writeExtras(context: Context, options: ArchiveOptions) {
    val job = currentCoroutineContext()
    if (options.listening) {
        val store = ListeningStore.get(context)
        for (table in listOf("sessions", "recaps")) {
            putNextEntry(ZipEntry("listening/$table.jsonl"))
            val writer = bufferedWriter()
            store.database { db ->
                db.rawQuery("SELECT * FROM $table", null).use { cursor ->
                    val names = cursor.columnNames
                    while (cursor.moveToNext()) {
                        job.ensureActive()
                        val row = JSONObject()
                        names.forEachIndexed { i, key ->
                            row.put(key, when (cursor.getType(i)) {
                                Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                                else -> cursor.getString(i)
                            })
                        }
                        writer.appendLine(row.toString())
                    }
                }
            }
            writer.flush()
            closeEntry()
        }
    }
    if (options.players) {
        val store = MscsStore(context)
        for (item in store.list()) {
            job.ensureActive()
            val id = item.getString("id")
            val bytes = ByteArrayOutputStream()
            MscsArchive.write(store.load(id), bytes)
            putNextEntry(ZipEntry("players/$id.mscs"))
            bytes.writeTo(this)
            closeEntry()
        }
    }
}

internal class ArchivePartialImport(cause: Throwable) : Exception(cause)

internal suspend fun validatePlayerArchives(folder: File) {
    for (file in File(folder, "players").listFiles().orEmpty()) {
        currentCoroutineContext().ensureActive()
        val manifest = file.inputStream().use(MscsArchive::read).manifest
        require(manifest.getString("id") == file.nameWithoutExtension)
    }
}

internal suspend fun restoreExtras(context: Context, folder: File) {
    val players = File(folder, "players").listFiles().orEmpty()
    if (players.isNotEmpty()) {
        val store = MscsStore(context)
        val ids = store.list().mapTo(hashSetOf()) { it.getString("id") }
        for (file in players) {
            currentCoroutineContext().ensureActive()
            val pack = file.inputStream().use(MscsArchive::read)
            val id = pack.manifest.getString("id")
            require(id == file.nameWithoutExtension)
            if (ids.add(id)) store.save(pack)
        }
    }
    val history = File(folder, "listening")
    if (!history.isDirectory) return
    val store = ListeningStore.get(context)
    val job = currentCoroutineContext()
    store.database { db ->
        db.inTransaction {
            for (table in listOf("sessions", "recaps")) {
                val columns = db.rawQuery("SELECT * FROM $table LIMIT 0", null).use { it.columnNames }
                File(history, "$table.jsonl").forEachLine { line ->
                    job.ensureActive()
                    val row = JSONObject(line)
                    val values = ContentValues()
                    for (key in columns) {
                        when (val value = row.opt(key)) {
                            null, JSONObject.NULL -> values.putNull(key)
                            is Number -> values.put(key, value.toLong())
                            else -> values.put(key, value.toString())
                        }
                    }
                    val key = if (table == "sessions") "session_id" else "id"
                    require(row.getString(key).isNotBlank())
                    val exists = db.rawQuery("SELECT 1 FROM $table WHERE $key=?", arrayOf(row.getString(key))).use { it.moveToFirst() }
                    if (!exists) db.insertOrThrow(table, null, values)
                }
            }
            // 重新按会话汇总，避免多次合并同一份备份时重复计数。
            db.execSQL("DELETE FROM track_totals")
            db.execSQL("""INSERT INTO track_totals
                SELECT merge_key, source, track_id, title, artists, album, SUM(counted), SUM(played_ms),
                MIN(started_at), MAX(started_at) FROM sessions WHERE played_ms > 0 OR counted = 1
                GROUP BY merge_key, source, track_id""")
        }
    }
    store.bump()
}

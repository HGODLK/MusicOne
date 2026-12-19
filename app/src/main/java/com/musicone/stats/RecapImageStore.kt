package com.musicone.stats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * 回顾要用的一张图：key 是逻辑身份（如 track:qq:123、artist:qq:mid、album:netease:456），
 * 同一张图被多期回顾引用时只存一份。url 是记录里的原图地址，ref 是实体引用（歌手、专辑）。
 */
internal data class RecapImageRequest(
    val key: String, val kind: String, val source: String, val url: String = "", val ref: String? = null, val name: String = "",
)

/** 图片当前状态：可用、还在补、确定缺失（多次重试仍失败，之后回到前台还会再试）。 */
internal enum class RecapImageState { PENDING, READY, MISSING }

internal data class RecapImageRow(
    val key: String, val kind: String, val source: String, val url: String, val ref: String?, val name: String,
    val file: String?, val state: RecapImageState, val attempts: Int, val nextTry: Long,
)

internal object RecapImageTables {
    fun create(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS recap_images (key TEXT PRIMARY KEY, kind TEXT NOT NULL, source TEXT NOT NULL, " +
            "url TEXT NOT NULL, ref TEXT, name TEXT NOT NULL, file TEXT, state TEXT NOT NULL, attempts INTEGER NOT NULL, " +
            "next_try INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS recap_image_uses (recap_id TEXT NOT NULL, key TEXT NOT NULL, PRIMARY KEY (recap_id, key))")
        db.execSQL("CREATE INDEX IF NOT EXISTS recap_image_uses_key ON recap_image_uses(key)")
    }
}

/**
 * 回顾图片库：独立目录、按内容哈希命名去重，不受普通缓存清理影响。
 * 只在删除回顾时清掉不再被任何回顾引用的图片。
 */
internal class RecapImageStore(context: Context, private val store: ListeningStore) {
    val directory: File = File(context.applicationContext.filesDir, "recap_images").apply { mkdirs() }

    /** 登记一期回顾用到的图片：新图记为待补；已有但缺地址的补上地址并重新排队。 */
    fun register(db: SQLiteDatabase, recapId: String, requests: Collection<RecapImageRequest>) {
        val now = System.currentTimeMillis()
        requests.forEach { request ->
            db.insertWithOnConflict("recap_images", null, ContentValues().apply {
                put("key", request.key); put("kind", request.kind); put("source", request.source); put("url", request.url)
                put("ref", request.ref); put("name", request.name); putNull("file"); put("state", RecapImageState.PENDING.name)
                put("attempts", 0); put("next_try", 0L); put("updated_at", now)
            }, SQLiteDatabase.CONFLICT_IGNORE)
            if (request.url.isNotBlank() || request.ref != null) db.execSQL(
                "UPDATE recap_images SET url = CASE WHEN url = '' THEN ? ELSE url END, ref = COALESCE(ref, ?), " +
                    "state = CASE WHEN state = 'MISSING' THEN 'PENDING' ELSE state END, " +
                    "attempts = CASE WHEN state = 'MISSING' THEN 0 ELSE attempts END WHERE key = ? AND state != 'READY'",
                arrayOf<Any?>(request.url, request.ref, request.key))
            db.insertWithOnConflict("recap_image_uses", null, ContentValues().apply {
                put("recap_id", recapId); put("key", request.key)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    /** 到期该补的图；foreground 为真时把确定缺失的也重试一次。 */
    fun due(now: Long, foreground: Boolean, limit: Int = 60): List<RecapImageRow> = store.database { db ->
        val missing = if (foreground) " OR state = 'MISSING'" else ""
        db.rawQuery("SELECT key, kind, source, url, ref, name, file, state, attempts, next_try FROM recap_images " +
            "WHERE (state = 'PENDING' AND next_try <= ?)$missing ORDER BY next_try LIMIT ?", arrayOf(now.toString(), limit.toString()))
            .use { c -> buildList { while (c.moveToNext()) add(c.row()) } }
    }

    /** 最近一次待重试的时间；没有就为空。 */
    fun nextRetry(): Long? = store.database { db ->
        db.rawQuery("SELECT MIN(next_try) FROM recap_images WHERE state = 'PENDING'", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    fun rows(keys: Collection<String>): Map<String, RecapImageRow> = if (keys.isEmpty()) emptyMap() else store.database { db ->
        keys.distinct().chunked(400).flatMap { chunk ->
            db.rawQuery("SELECT key, kind, source, url, ref, name, file, state, attempts, next_try FROM recap_images WHERE key IN (" +
                chunk.joinToString(",") { "?" } + ")", chunk.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(c.row()) } }
        }.associateBy { it.key }
    }

    fun markReady(key: String, file: String) = store.database { db ->
        db.update("recap_images", ContentValues().apply {
            put("file", file); put("state", RecapImageState.READY.name); put("updated_at", System.currentTimeMillis())
        }, "key = ?", arrayOf(key))
    }

    /** 失败退避：1 分钟、10 分钟、1 小时；三次之后记为缺失，等下次回到前台再试。 */
    fun markFailed(row: RecapImageRow, now: Long) = store.database { db ->
        val attempts = row.attempts + 1
        val delay = RETRY_DELAYS.getOrNull(attempts - 1)
        db.update("recap_images", ContentValues().apply {
            put("attempts", attempts); put("updated_at", now)
            if (delay == null) { put("state", RecapImageState.MISSING.name); put("next_try", 0L) }
            else { put("state", RecapImageState.PENDING.name); put("next_try", now + delay) }
        }, "key = ?", arrayOf(row.key))
    }

    fun file(name: String): File = File(directory, name)

    /** 图片库占用字节数，给缓存管理页显示。 */
    fun bytes(): Long = directory.listFiles()?.sumOf { it.length() } ?: 0L

    /** 删除回顾后调用：去掉无人引用的图片记录，再删掉没有任何记录指向的文件。 */
    fun collectGarbage() {
        val live = store.database { db ->
            db.execSQL("DELETE FROM recap_images WHERE key NOT IN (SELECT key FROM recap_image_uses)")
            db.rawQuery("SELECT DISTINCT file FROM recap_images WHERE file IS NOT NULL", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
        }
        directory.listFiles()?.forEach { file -> if (file.name !in live && !file.name.endsWith(".tmp")) file.delete() }
    }

    private fun android.database.Cursor.row() = RecapImageRow(getString(0), getString(1), getString(2), getString(3),
        if (isNull(4)) null else getString(4), getString(5), if (isNull(6)) null else getString(6),
        runCatching { RecapImageState.valueOf(getString(7)) }.getOrDefault(RecapImageState.PENDING), getInt(8), getLong(9))

    companion object {
        val RETRY_DELAYS = listOf(60_000L, 600_000L, 3_600_000L)
        @Volatile private var shared: RecapImageStore? = null
        fun get(context: Context): RecapImageStore = shared ?: synchronized(this) {
            shared ?: RecapImageStore(context, ListeningStore.get(context)).also { shared = it }
        }
    }
}

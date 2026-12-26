package com.musicone.stats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** 一次播放会话写入时带的资料；输出信息在会话开始时取一次。 */
internal data class ListeningStart(
    val sessionId: String, val startedAt: Long, val source: String, val trackId: String,
    val title: String, val artists: String, val album: String, val durationMs: Long,
    val quality: String?, val lossless: Boolean, val hiRes: Boolean, val usb: Boolean, val autoMix: Boolean,
    val artworkUrl: String = "", val artistList: List<ListeningArtist> = emptyList(),
    val albumId: String = "", val albumRef: com.musicone.source.sdk.SourceEntityRef? = null,
)

/** 聚合用的一行明细；v1 旧记录没有封面和实体引用，对应字段为空。 */
internal data class ListeningRow(
    val startedAt: Long, val day: Int, val hour: Int, val weekday: Int, val source: String, val trackId: String,
    val mergeKey: String, val title: String, val artists: String, val album: String, val durationMs: Long,
    val playedMs: Long, val counted: Boolean, val lossless: Boolean, val hiRes: Boolean, val usb: Boolean, val autoMix: Boolean,
    val artworkUrl: String = "", val artistList: List<ListeningArtist> = listeningArtists(artists).map { ListeningArtist(it) },
    val albumId: String = "", val albumRef: com.musicone.source.sdk.SourceEntityRef? = null,
)

/** 每首歌在某个音源上的累计次数与时长。 */
internal data class ListeningTrackTotal(
    val mergeKey: String, val source: String, val trackId: String, val title: String, val artists: String,
    val album: String, val plays: Int, val playedMs: Long, val firstAt: Long, val lastAt: Long,
)

/** 已生成的回顾：数据快照在生成时定下，之后改动明细不影响。 */
internal data class ListeningRecapRecord(val id: String, val kind: String, val period: String, val createdAt: Long,
    val shown: Boolean, val data: JSONObject)

/**
 * 本机听歌记录，只存在应用私有目录，不上传。
 * sessions 是每次播放的明细，track_totals 是每首歌在各音源的累计计数，recaps 存回顾快照。
 * 方法都会读写数据库，不要在主线程调用。
 */
internal class ListeningStore private constructor(helper: SQLiteOpenHelper) {
    private val db: SQLiteDatabase by lazy { helper.writableDatabase }
    private val mutableRevision = MutableStateFlow(0L)
    /** 数据变动计数，页面据此刷新。 */
    val revision = mutableRevision.asStateFlow()

    /** 新会话开始：先落一行，播放过程中随进度更新，被杀进程也不会整条丢掉。 */
    @Synchronized fun start(item: ListeningStart) {
        val local = listeningLocal(item.startedAt)
        db.insertWithOnConflict("sessions", null, ContentValues().apply {
            put("session_id", item.sessionId); put("started_at", item.startedAt)
            put("day", listeningDay(local.toLocalDate())); put("hour", local.hour); put("weekday", local.dayOfWeek.value)
            put("source", item.source); put("track_id", item.trackId)
            put("merge_key", listeningMergeKey(item.title, item.artists, item.source, item.trackId))
            put("title", item.title); put("artists", item.artists); put("album", item.album)
            put("duration_ms", item.durationMs); put("played_ms", 0L); put("counted", 0); put("ended", 0)
            put("quality", item.quality); put("lossless", item.lossless.bit()); put("hires", item.hiRes.bit())
            put("usb", item.usb.bit()); put("automix", item.autoMix.bit())
            put("artwork_url", item.artworkUrl); put("artist_refs", item.artistList.toStoredJson())
            put("album_id", item.albumId); put("album_ref", item.albumRef?.toStoredText())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** 收听时长只增不减；跨过 65% 的那一刻记一次播放并累加到这首歌的总数。 */
    @Synchronized fun progress(sessionId: String, playedMs: Long, ended: Boolean, endReason: String?) {
        var newlyCounted = false
        db.beginTransaction()
        try {
            val row = db.rawQuery("SELECT played_ms, counted, duration_ms, merge_key, source, track_id, title, artists, album, started_at " +
                "FROM sessions WHERE session_id = ?", arrayOf(sessionId)).use { c ->
                if (!c.moveToFirst()) null else listOf(c.getLong(0), c.getInt(1).toLong(), c.getLong(2), c.getString(3), c.getString(4),
                    c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getLong(9))
            } ?: return
            val oldPlayed = row[0] as Long
            val wasCounted = row[1] as Long == 1L
            val played = maxOf(oldPlayed, playedMs)
            val counts = wasCounted || listeningCounts(played, row[2] as Long)
            db.update("sessions", ContentValues().apply {
                put("played_ms", played); put("counted", counts.bit())
                if (ended) { put("ended", 1); put("end_reason", endReason) }
            }, "session_id = ?", arrayOf(sessionId))
            val delta = played - oldPlayed
            newlyCounted = counts && !wasCounted
            if (delta > 0 || newlyCounted) {
                val key = arrayOf(row[3] as String, row[4] as String, row[5] as String)
                val now = System.currentTimeMillis()
                db.insertWithOnConflict("track_totals", null, ContentValues().apply {
                    put("merge_key", key[0]); put("source", key[1]); put("track_id", key[2])
                    put("title", row[6] as String); put("artists", row[7] as String); put("album", row[8] as String)
                    put("plays", 0); put("played_ms", 0L); put("first_at", row[9] as Long); put("last_at", row[9] as Long)
                }, SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL("UPDATE track_totals SET played_ms = played_ms + ?, plays = plays + ?, last_at = ? " +
                    "WHERE merge_key = ? AND source = ? AND track_id = ?",
                    arrayOf<Any>(delta, if (newlyCounted) 1 else 0, now, key[0], key[1], key[2]))
            }
            db.setTransactionSuccessful()
            // 播放中每次进度都通知会让统计页反复重算，只在会话结束或刚计入一次时通知。
            if (ended || newlyCounted) mutableRevision.value++
        } finally { db.endTransaction() }
    }

    /** 读一段日期内的明细（含两端），给统计聚合用。 */
    @Synchronized fun rows(days: IntRange): List<ListeningRow> = db.rawQuery(
        "SELECT started_at, day, hour, weekday, source, track_id, merge_key, title, artists, album, duration_ms, played_ms, counted, " +
            "lossless, hires, usb, automix, artwork_url, artist_refs, album_id, album_ref " +
            "FROM sessions WHERE day BETWEEN ? AND ? AND played_ms > 0 ORDER BY started_at",
        arrayOf(days.first.toString(), days.last.toString())).use { c ->
        buildList {
            while (c.moveToNext()) add(ListeningRow(c.getLong(0), c.getInt(1), c.getInt(2), c.getInt(3), c.getString(4), c.getString(5),
                c.getString(6), c.getString(7), c.getString(8), c.getString(9), c.getLong(10), c.getLong(11), c.getInt(12) == 1,
                c.getInt(13) == 1, c.getInt(14) == 1, c.getInt(15) == 1, c.getInt(16) == 1,
                c.getString(17).orEmpty(), storedListeningArtists(c.getString(18), c.getString(8)),
                c.getString(19).orEmpty(), storedEntityRef(c.getString(20))))
        }
    }

    /** 有计数播放的最早一天；没有记录时为空。 */
    @Synchronized fun firstDay(): Int? = db.rawQuery("SELECT MIN(day) FROM sessions WHERE counted = 1", null).use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
    }

    /** 按歌名或歌手模糊查某首歌的累计数据，各音源分开返回。 */
    @Synchronized fun findTracks(query: String, limit: Int = 20): List<ListeningTrackTotal> {
        val pattern = "%" + query.trim().replace("%", "").replace("_", "") + "%"
        return db.rawQuery("SELECT merge_key, source, track_id, title, artists, album, plays, played_ms, first_at, last_at FROM track_totals " +
            "WHERE title LIKE ? OR artists LIKE ? ORDER BY plays DESC, played_ms DESC LIMIT ?",
            arrayOf(pattern, pattern, limit.toString())).use { c ->
            buildList { while (c.moveToNext()) add(ListeningTrackTotal(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                c.getString(4), c.getString(5), c.getInt(6), c.getLong(7), c.getLong(8), c.getLong(9))) }
        }
    }

    @Synchronized fun recaps(): List<ListeningRecapRecord> = db.rawQuery(
        "SELECT id, kind, period, created_at, shown, data FROM recaps ORDER BY period DESC, kind DESC", null).use { c ->
        buildList { while (c.moveToNext()) add(ListeningRecapRecord(c.getString(0), c.getString(1), c.getString(2), c.getLong(3),
            c.getInt(4) == 1, runCatching { JSONObject(c.getString(5)) }.getOrDefault(JSONObject()))) }
    }

    /** 取一期在 before 之前生成的回顾；没有就为空。 */
    @Synchronized fun recapBefore(id: String, before: Long): ListeningRecapRecord? = db.rawQuery(
        "SELECT id, kind, period, created_at, shown, data FROM recaps WHERE id = ? AND created_at < ?", arrayOf(id, before.toString())).use { c ->
        if (!c.moveToFirst()) null else ListeningRecapRecord(c.getString(0), c.getString(1), c.getString(2), c.getLong(3),
            c.getInt(4) == 1, runCatching { JSONObject(c.getString(5)) }.getOrDefault(JSONObject()))
    }

    internal fun updateRecapIn(db: SQLiteDatabase, id: String, data: JSONObject, createdAt: Long) {
        db.update("recaps", ContentValues().apply { put("data", data.toString()); put("created_at", createdAt) }, "id = ?", arrayOf(id))
    }

    @Synchronized fun hasRecap(id: String): Boolean =
        db.rawQuery("SELECT 1 FROM recaps WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }

    @Synchronized fun putRecap(record: ListeningRecapRecord) {
        putRecapIn(db, record)
        mutableRevision.value++
    }

    internal fun putRecapIn(db: SQLiteDatabase, record: ListeningRecapRecord) {
        db.insertWithOnConflict("recaps", null, ContentValues().apply {
            put("id", record.id); put("kind", record.kind); put("period", record.period); put("created_at", record.createdAt)
            put("shown", record.shown.bit()); put("data", record.data.toString())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized fun markShown(id: String) {
        db.update("recaps", ContentValues().apply { put("shown", 1) }, "id = ?", arrayOf(id))
    }

    /** 清空明细与累计；已生成的回顾快照保留。 */
    @Synchronized fun clear() {
        db.delete("sessions", null, null)
        db.delete("track_totals", null, null)
        mutableRevision.value++
    }

    private fun Boolean.bit() = if (this) 1 else 0

    /** 回顾图片库与明细同库，便于在一个事务里登记回顾和它用到的图片。 */
    internal fun <T> database(block: (SQLiteDatabase) -> T): T = synchronized(this) { block(db) }
    internal fun bump() { mutableRevision.value++ }

    private class Helper(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE sessions (session_id TEXT PRIMARY KEY, started_at INTEGER NOT NULL, day INTEGER NOT NULL, " +
                "hour INTEGER NOT NULL, weekday INTEGER NOT NULL, source TEXT NOT NULL, track_id TEXT NOT NULL, merge_key TEXT NOT NULL, " +
                "title TEXT NOT NULL, artists TEXT NOT NULL, album TEXT NOT NULL, duration_ms INTEGER NOT NULL, played_ms INTEGER NOT NULL, " +
                "counted INTEGER NOT NULL, ended INTEGER NOT NULL, end_reason TEXT, quality TEXT, lossless INTEGER NOT NULL, " +
                "hires INTEGER NOT NULL, usb INTEGER NOT NULL, automix INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX sessions_day ON sessions(day)")
            db.execSQL("CREATE INDEX sessions_key ON sessions(merge_key)")
            db.execSQL("CREATE TABLE track_totals (merge_key TEXT NOT NULL, source TEXT NOT NULL, track_id TEXT NOT NULL, " +
                "title TEXT NOT NULL, artists TEXT NOT NULL, album TEXT NOT NULL, plays INTEGER NOT NULL, played_ms INTEGER NOT NULL, " +
                "first_at INTEGER NOT NULL, last_at INTEGER NOT NULL, PRIMARY KEY (merge_key, source, track_id))")
            db.execSQL("CREATE TABLE recaps (id TEXT PRIMARY KEY, kind TEXT NOT NULL, period TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, shown INTEGER NOT NULL, data TEXT NOT NULL)")
            upgradeToV2(db)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) upgradeToV2(db)
        }

        /** v2：明细补封面与歌手、专辑实体引用；新增回顾图片库的两张表。旧行这些列为空。 */
        private fun upgradeToV2(db: SQLiteDatabase) {
            listOf("artwork_url", "artist_refs", "album_id", "album_ref").forEach { column ->
                runCatching { db.execSQL("ALTER TABLE sessions ADD COLUMN $column TEXT") }
            }
            RecapImageTables.create(db)
        }
    }

    companion object {
        @Volatile private var shared: ListeningStore? = null
        fun get(context: Context): ListeningStore = shared ?: synchronized(this) {
            shared ?: ListeningStore(Helper(context.applicationContext, "listening.db")).also { shared = it }
        }
        /** 测试用内存库。 */
        fun inMemory(context: Context) = ListeningStore(Helper(context, null))
    }
}

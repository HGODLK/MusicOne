package com.musicone.stats

import com.musicone.MusicSource
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** 回顾的种类：月度在当月最后一天回顾本月，年度在次年 1 月回顾上一年。 */
internal enum class ListeningRecapKind(val id: String, val minDays: Int) {
    MONTH("month", MONTHLY_RECAP_DAYS), YEAR("year", YEARLY_RECAP_DAYS);
    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } }
}

/**
 * 回顾的生成规则：
 * - 月度在当月最后一天生成，年度在次年生成；月度要求当月至少 7 天听过歌，年度要求至少 90 天；“听过歌”指当天至少一次计数播放。
 * - 月度只在当月最后一天自动播放一次，不会和元旦的年度回顾撞在一起；那天没打开的，之后补生成到往期列表，不再自动弹。
 * - 生成时把数据存成快照，之后清空记录也不影响。最后一天生成的月度还缺当天剩下的记录，等月份结束后补全一次。
 */
internal object ListeningRecaps {
    /** 补齐所有该有但还没生成的回顾，返回现在该自动播放、且还没播过的，年度在前。 */
    fun refresh(store: ListeningStore, today: LocalDate = LocalDate.now(), images: RecapImageStore? = null): List<ListeningRecapRecord> {
        val first = store.firstDay()?.let(::listeningDate)
        if (first != null) {
            val thisMonth = YearMonth.from(today)
            var month = YearMonth.from(first)
            val lastMonth = if (today == thisMonth.atEndOfMonth()) thisMonth else thisMonth.minusMonths(1)
            while (!month.isAfter(lastMonth)) {
                generate(store, images, ListeningRecapKind.MONTH, month.toString(), month.atDay(1), month.atEndOfMonth(), autoShow(ListeningRecapKind.MONTH, month.toString(), today))
                if (month.isBefore(thisMonth)) complete(store, images, month)
                month = month.plusMonths(1)
            }
            for (year in first.year until today.year) generate(store, images, ListeningRecapKind.YEAR, year.toString(),
                LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), autoShow(ListeningRecapKind.YEAR, year.toString(), today))
        }
        return store.recaps().filter { !it.shown && ListeningRecapKind.of(it.kind)?.let { kind -> autoShow(kind, it.period, today) } == true }
            .sortedBy { if (it.kind == ListeningRecapKind.YEAR.id) 0 else 1 }
    }

    /** 自动播放窗口：月度回顾只在当月最后一天，年度回顾只在次年 1 月里。 */
    fun autoShow(kind: ListeningRecapKind, period: String, today: LocalDate): Boolean = when (kind) {
        ListeningRecapKind.MONTH -> YearMonth.from(today).let { period == it.toString() && today == it.atEndOfMonth() }
        ListeningRecapKind.YEAR -> period == (today.year - 1).toString() && today.monthValue == 1
    }

    private fun generate(store: ListeningStore, images: RecapImageStore?, kind: ListeningRecapKind, period: String,
        from: LocalDate, to: LocalDate, autoShow: Boolean) {
        val id = "${kind.id}:$period"
        if (store.hasRecap(id)) return
        val days = listeningDay(from)..listeningDay(to)
        val listened = store.rows(days).filter { it.counted }.map { it.day }.distinct().size
        if (listened < kind.minDays) return
        val build = ListeningRecapBuilder(kind, period, days, store.rows(0..days.last), store.firstDay()).build()
        val record = ListeningRecapRecord(id, kind.id, period, System.currentTimeMillis(), shown = !autoShow, data = build.data)
        // 回顾和它用到的图片在同一个事务里登记，避免只记了一半。
        store.database { db ->
            db.beginTransaction()
            try {
                store.putRecapIn(db, record)
                images?.register(db, id, build.images)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        store.bump()
    }

    /**
     * 补全在当月最后一天提前生成的月度快照，只做一次。
     * 期间清空过记录时重算结果会变少，这时保留原来的数据，只更新时间。
     */
    private fun complete(store: ListeningStore, images: RecapImageStore?, month: YearMonth) {
        val id = "${ListeningRecapKind.MONTH.id}:$month"
        val end = month.plusMonths(1).atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val record = store.recapBefore(id, end) ?: return
        val days = listeningDay(month.atDay(1))..listeningDay(month.atEndOfMonth())
        val build = ListeningRecapBuilder(ListeningRecapKind.MONTH, record.period, days, store.rows(0..days.last), store.firstDay()).build()
        val fuller = recapPlayedMs(build.data) >= recapPlayedMs(record.data)
        store.database { db ->
            db.beginTransaction()
            try {
                store.updateRecapIn(db, id, if (fuller) build.data else record.data, System.currentTimeMillis())
                if (fuller && images != null) {
                    db.delete("recap_image_uses", "recap_id = ?", arrayOf(id))
                    images.register(db, id, build.images)
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        if (fuller) images?.collectGarbage()
        store.bump()
    }

    private fun recapPlayedMs(data: JSONObject) = data.optJSONObject("totals")?.optLong("playedMs") ?: data.optLong("playedMs")

    /** 删除一期回顾，并清掉不再被任何回顾引用的图片。 */
    fun delete(store: ListeningStore, images: RecapImageStore, id: String) {
        store.database { db ->
            db.delete("recaps", "id = ?", arrayOf(id))
            db.delete("recap_image_uses", "recap_id = ?", arrayOf(id))
        }
        images.collectGarbage()
        store.bump()
    }

    /** 回顾标题，例如“2026 年 11 月回顾”“2026 年度回顾”。 */
    fun title(record: ListeningRecapRecord): String = when (ListeningRecapKind.of(record.kind)) {
        ListeningRecapKind.YEAR -> "${record.period} 年度回顾"
        else -> record.period.split('-').let { "${it[0]} 年 ${it.getOrElse(1) { "" }.trimStart('0')} 月回顾" }
    }
}

internal fun sourceLabel(id: String): String = runCatching { MusicSource.fromId(id).label }.getOrNull()?.takeIf { it.isNotBlank() } ?: id

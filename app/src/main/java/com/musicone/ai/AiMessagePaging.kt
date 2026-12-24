package com.musicone

import android.database.sqlite.SQLiteDatabase

internal data class AiMessagePage(val messages: List<AiChatMessageUi>, val positions: Map<String, Int>, val hasEarlier: Boolean)

internal const val MIO_RECENT_PAGE = 30
internal const val MIO_EARLIER_PAGE = 20

/** 界面分页和发给模型的上下文窗口分开管，这里只加载当前这一页，不删本地旧记录。 */
internal fun SQLiteDatabase.aiMessagePage(before: Int? = null, limit: Int = if (before == null) MIO_RECENT_PAGE else MIO_EARLIER_PAGE): AiMessagePage {
    val size = limit.coerceIn(1, 100)
    val rows = mutableListOf<Pair<Int, AiChatMessageUi>>()
    val where = if (before == null) "" else "WHERE position<?"
    val args = if (before == null) arrayOf((size + 1).toString()) else arrayOf(before.toString(), (size + 1).toString())
    rawQuery("SELECT position,data FROM ui_messages $where ORDER BY position DESC LIMIT ?", args).use { cursor ->
        while (rows.size < size && cursor.moveToNext()) {
            rows += cursor.getInt(0) to org.json.JSONObject(cursor.getString(1)).toAiMessage()
        }
        val page = rows.asReversed()
        return AiMessagePage(page.map { it.second }, page.associate { it.second.id to it.first }, cursor.count > size)
    }
}

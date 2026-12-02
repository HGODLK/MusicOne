package com.musicone

import org.json.JSONArray
import org.json.JSONObject

/** 一次需要落盘的快照变化：[state] 是当前曲目、播放模式和原始顺序的小快照；[queue] 非空时整份队列也要重写。 */
internal class MixedPlaybackSnapshotChange(val state: JSONObject, val queue: List<MusicTrack>?) {
    /** 合成旧版单份快照格式，恢复和测试共用同一套解析。 */
    fun snapshot(): JSONObject = mixedPlaybackSnapshot(state,
        JSONArray().apply { queue.orEmpty().forEach { put(it.toStoredTrackJson()) } })
}

internal fun mixedPlaybackSnapshot(state: JSONObject, queue: JSONArray): JSONObject =
    JSONObject(state.toString()).put("queue", queue)

/**
 * 跨音源播放快照的增量编码：队列与小状态分开判断。
 * 切歌、换模式只重写小状态；只有落盘字段真的变了才整份重写队列（几千首的队列编码一次就是几十 MB 临时分配）。
 */
internal class MixedPlaybackSnapshotEncoding {
    private data class State(val currentId: String?, val order: List<String>, val shuffle: Boolean,
        val repeat: RepeatMode, val radio: Boolean)
    private var previousState: State? = null
    private var previousQueue: List<MusicTrack>? = null

    fun contentIfChanged(state: MusicOneUiState): MixedPlaybackSnapshotChange? {
        val current = state.currentTrack
        if (current == null && state.queue.isNotEmpty()) return null
        val next = State(current?.id, state.queueOrder.originalIds, state.shuffle, state.repeatMode, state.radioActive)
        val queueChanged = previousQueue?.let { !sameStoredQueue(it, state.queue) } ?: true
        if (!queueChanged && previousState == next) return null
        previousState = next
        if (queueChanged) previousQueue = state.queue
        val encoded = JSONObject().put("version", 1).put("current", next.currentId ?: JSONObject.NULL)
            .put("shuffle", next.shuffle).put("repeat", next.repeat.name).put("radio", next.radio)
            .put("order", JSONArray(next.order))
        return MixedPlaybackSnapshotChange(encoded, if (queueChanged) state.queue else null)
    }

    /** 写盘失败时丢掉记忆，下次保存重新整份写，不能让磁盘停在旧内容上。 */
    fun invalidate() {
        previousState = null
        previousQueue = null
    }
}

/** 歌词、试听地址不落盘，它们变化不算队列变化。 */
private fun sameStoredQueue(old: List<MusicTrack>, new: List<MusicTrack>): Boolean {
    if (old === new) return true
    if (old.size != new.size) return false
    for (index in old.indices) {
        val a = old[index]
        val b = new[index]
        if (a !== b && a.copy(lyrics = b.lyrics, previewUrl = b.previewUrl) != b) return false
    }
    return true
}

package com.musicone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONArray
import org.json.JSONObject

/**
 * 保存跨音源的播放队列和进度快照，不绑定当前浏览的主音源；首次读取时兼容旧版 QQ 快照。
 * 队列存独立文件（几千首时有数 MB），当前曲目/模式与进度各存一份小偏好：
 * 每 5 秒的进度保存、切歌都不再整份重写队列，也不让整份队列字符串常驻在偏好内存里。
 */
internal class MixedPlaybackPersistence(context: Context) {
    private val preferences = context.getSharedPreferences("mixed_playback_snapshot", Context.MODE_PRIVATE)
    private val progress = context.getSharedPreferences(PROGRESS_PREFERENCES, Context.MODE_PRIVATE)
    private val queueFile = AtomicFile(mixedPlaybackQueueFile(context))
    private val legacy = LegacyPlaybackSnapshotStore(context)
    private val lifetime = SupervisorJob()
    private val encoding = MixedPlaybackSnapshotEncoding()
    private val writer = PlaybackSnapshotWriter(CoroutineScope(lifetime + Dispatchers.IO)) { state, position ->
        try {
            encoding.contentIfChanged(state)?.let { change ->
                change.queue?.let(::writeQueue)
                // 旧版整份快照与旧进度键一并移除，之后只认新布局，避免回退恢复旧队列
                preferences.edit().putString(STATE_KEY, change.state.toString())
                    .remove(LEGACY_SNAPSHOT_KEY).remove(POSITION_KEY).saveOffMainThread()
            }
            progress.edit().putLong(POSITION_KEY, position.coerceAtLeast(0)).saveOffMainThread()
        } catch (_: Exception) {
            encoding.invalidate()
            android.util.Log.w("MusicPlayback", "保存混合播放进度失败")
        }
    }
    private var restored = false
    private var lastProgressBucket = -1L

    fun restore(source: MusicSource, state: MusicOneUiState): PlaybackRestore? {
        if (restored || state.currentTrack != null) return null
        restored = true
        val saved = readSnapshot()
        val legacySnapshot = if (saved == null) legacy.read() else null
        val next = if (saved != null) saved.toMixedPlaybackState(state) else legacySnapshot?.let { previous ->
            restorePlaybackSnapshot(previous.queue, previous.currentTrackId, previous.originalQueueIds,
                previous.shuffle, previous.repeatMode, previous.radioActive, state)
        }
        if (next == null) return null
        val current = requireNotNull(next.currentTrack)
        val fallback = preferences.getLong(POSITION_KEY, legacySnapshot?.positionMs ?: 0L)
        val position = progress.getLong(POSITION_KEY, fallback).coerceAtLeast(0L)
            .let { if (current.durationMs > 0) it.coerceAtMost(current.durationMs) else it }
        resetProgressBucket(position)
        return PlaybackRestore(next, position)
    }
    fun save(state: MusicOneUiState, position: Long) { if (state.currentTrack != null) writer.save(state, position) }
    // 只在明确清空时写入空快照，阻止重启后回退恢复旧队列。
    fun clearQueue() { writer.save(MusicOneUiState(), 0L); resetProgressBucket(0L) }
    fun saveProgressIfNeeded(state: MusicOneUiState, position: Long) {
        val bucket = position / 5_000L
        if (bucket != lastProgressBucket) { lastProgressBucket = bucket; save(state, position) }
    }
    fun resetProgressBucket(position: Long) { lastProgressBucket = position / 5_000L }
    fun close() { writer.close(); lifetime.complete() }

    /** 新布局优先；只有旧版整份快照时按旧格式读，写入新布局后旧键即删除。 */
    private fun readSnapshot(): JSONObject? {
        preferences.getString(STATE_KEY, null)?.let { raw ->
            val state = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val queue = runCatching { JSONArray(String(queueFile.readFully(), Charsets.UTF_8)) }.getOrNull() ?: JSONArray()
            return mixedPlaybackSnapshot(state, queue)
        }
        return preferences.getString(LEGACY_SNAPSHOT_KEY, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    /** 逐首编码直接写进文件，不在内存里拼整份队列字符串；写到一半失败时保留旧文件。 */
    private fun writeQueue(queue: List<MusicTrack>) {
        queueFile.baseFile.parentFile?.mkdirs()
        val output = queueFile.startWrite()
        try {
            val text = output.bufferedWriter(Charsets.UTF_8)
            text.write("[")
            queue.forEachIndexed { index, track ->
                if (index > 0) text.write(",")
                text.write(track.toStoredTrackJson().toString())
            }
            text.write("]")
            text.flush()
            queueFile.finishWrite(output)
        } catch (error: Exception) {
            queueFile.failWrite(output)
            throw error
        }
    }

    private companion object {
        const val PROGRESS_PREFERENCES = "mixed_playback_progress"
        const val STATE_KEY = "state"
        const val LEGACY_SNAPSHOT_KEY = "snapshot"
        const val POSITION_KEY = "position"
    }
}

internal fun mixedPlaybackQueueFile(context: Context) = File(File(context.filesDir, "playback"), "mixed_queue.json")

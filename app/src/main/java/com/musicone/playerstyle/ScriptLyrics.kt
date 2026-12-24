package com.musicone.playerstyle

import androidx.compose.runtime.*
import com.musicone.playerpage.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 歌词只在内容变化时传入隔离进程，拖动时只传时钟和索引。索引从 1 开始，0 表示尚未开唱。 */
internal fun scriptLyricIndex(lines: List<PlayerLyricLine>, timeMs: Long): Int {
    var low = 0
    var high = lines.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (lines[mid].timeMs <= timeMs) low = mid + 1 else high = mid
    }
    return low
}

internal class ScriptLyricFrame(now: PlayerPageTimeline, lyrics: PlayerLyrics?, target: Long?) {
    private val data = lyrics?.takeIf { it.trackId == now.trackId }
    val lines = data?.takeIf { it.state == PlayerLyricsState.READY }?.lines.orEmpty()
    private val lead = data?.lineLeadMs ?: 0L
    val position = now.positionMs
    val seek = target?.takeIf { now.durationMs > 0 }?.coerceIn(0L, now.durationMs)
    val currentIndex = scriptLyricIndex(lines, position + lead)
    val seekIndex = seek?.let { scriptLyricIndex(lines, it + lead) }
    val state = data?.state?.name ?: "UNAVAILABLE"

    // 具名接口的前 57 列由基础字段和可选舞台信号占用，未开舞台时补空位。
    fun fields(stageInputs: Boolean) = (if (stageInputs) emptyList() else List(stageSources.size + 1) { "" }) +
        listOf(state, lead, data?.wordLeadMs ?: 0L, currentIndex, seek ?: "", seekIndex ?: "")
    fun changedFrom(old: ScriptLyricFrame) = lines !== old.lines || data !== old.data ||
        currentIndex != old.currentIndex || seek != old.seek
}

internal class ScriptDrag(val owner: Any, val track: String, val generation: Long, val position: Long) {
    fun target(now: PlayerPageTimeline) = position.takeIf { track == now.trackId && generation == now.generation }
}

@Composable
internal fun BindScriptLyrics(session: ScriptSession, env: MscsEnvironment) {
    val preview = env.playback.seekPreview.position.collectAsState()
    val read = remember(env, preview) { {
        val now = env.context.timeline
        ScriptLyricFrame(now, env.context.lyricsDataOrNull(),
            env.runtime.simulatedSeek ?: env.runtime.scriptDrag?.target(now) ?: preview.value)
    } }
    SideEffect { session.lyrics = read }
    LaunchedEffect(session, read) {
        var last: ScriptLyricFrame? = null
        snapshotFlow { read() }.collect { frame ->
            if (last?.let(frame::changedFrom) == true) session.lyricsChanged()
            last = frame
        }
    }
}

internal class ScriptLyricTransfer {
    private var sent: List<PlayerLyricLine>? = null

    suspend fun prepare(read: () -> ScriptLyricFrame, valid: () -> Boolean, send: suspend (String) -> Unit): ScriptLyricFrame? {
        var frame = read()
        // 传输期间可能切歌，回调前重新核对当前歌词和拖动目标。
        while (sent !== frame.lines) {
            sync(frame.lines, send)
            if (!valid()) return null
            frame = read()
        }
        return frame
    }

    suspend fun sync(lines: List<PlayerLyricLine>, send: suspend (String) -> Unit) {
        if (sent === lines) return
        withContext(Dispatchers.Default) {
            val chunk = StringBuilder()
            suspend fun flush() {
                if (chunk.isEmpty()) return
                send("\u0000." + chunk.toString())
                chunk.clear()
            }
            suspend fun record(record: String) {
                if (chunk.length + record.length > 8192) flush()
                // 单行内容很长时分片，不截断 UTF-16 代理对。
                var start = 0
                while (record.length - start > 8192) {
                    var end = start + 8192
                    if (record[end - 1].isHighSurrogate()) end--
                    send("\u0000+" + record.substring(start, end))
                    start = end
                }
                chunk.append(record, start, record.length)
            }
            record("R\t")
            for (line in lines) {
                record("L\t${line.timeMs}\t${escapeLyric(line.text)}\t${escapeLyric(line.translation)}\t${escapeLyric(line.transliteration)}\t")
                for (word in line.words) record("W\t${word.startMs}\t${word.endMs}\t${escapeLyric(word.text)}\t")
            }
            record("F\t")
            flush()
        }
        sent = lines
    }
}

private fun escapeLyric(text: String?) = text.orEmpty().replace("%", "%25").replace("\t", "%09")
    .replace("\n", "%0A").replace("\u0000", "%00")

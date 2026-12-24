package com.musicone.playerstyle

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select

private data class ScriptEvent(val name: String, val at: Long = SystemClock.uptimeMillis())
internal class ScriptSession(private val owner: ScriptProgram? = null) {
    private val inbox = Channel<ScriptEvent>(32)
    // 动效帧只保留最新一次通知，不占用交互队列。
    private val frames = if (owner?.frames == true) Channel<Unit>(Channel.CONFLATED) else null
    fun frame() { frames?.trySend(Unit) }
    var frameValues: () -> List<Any> = { emptyList() }
    private val playbackEvents = Channel<ScriptEvent>(Channel.CONFLATED)
    private val trackEvents = Channel<ScriptEvent>(Channel.CONFLATED)
    private val lyricEvents = Channel<Unit>(Channel.CONFLATED)
    var lyrics: (() -> ScriptLyricFrame)? = null
    fun lyricsChanged() { lyricEvents.trySend(Unit) }
    var failed by mutableStateOf(false)
    var opened by mutableStateOf(false)
    var marks by mutableStateOf(emptyList<ScriptMark>())
    var snapshot: (String) -> List<Any> = { emptyList() }
    var apply: (String, String) -> Unit = { _, _ -> }
    var variable: (String, String) -> Boolean = { _, _ -> false }
    var valid: () -> Boolean = { false }
    fun input(name: String) {
        val event = ScriptEvent(name)
        if (inbox.trySend(event).isFailure) {
            when (name) {
                "track" -> trackEvents.trySend(event)
                "playback" -> playbackEvents.trySend(event)
                else -> owner?.let { it.dropped++ }
            }
        }
    }

    suspend fun run(context: Context, program: ScriptProgram) = coroutineScope {
        val link = ScriptLink(context)
        var timer: Job? = null
        var lastWrite = -1000L
        val prefs = withContext(Dispatchers.IO) { context.getSharedPreferences(program.store, Context.MODE_PRIVATE) }
        try {
            val transfer = if (program.lyricInputs) ScriptLyricTransfer() else null
            val api = program.settings
            val store = api?.let { createMscsValueStore(mscsPreferences(context)) }
            var sent: String? = null
            program.diagnostic = "启动中"
            program.warning = ""
            program.dropped = 0
            link.open(program.source)
            var event = ScriptEvent("open")
            while (isActive && valid()) {
                val name = event.name
                val extra = if (transfer == null) emptyList() else {
                    val frame = transfer.prepare(requireNotNull(lyrics), valid) { link.step(it) } ?: break
                    frame.fields(program.stageInputs)
                }
                val requested = snapshot(name)
                val suffix = if (program.logic) {
                    val padding = if (requested.size + 2 + extra.size < 57) List(57 - requested.size - 2 - extra.size) { "" } else emptyList()
                    padding + frameValues()
                } else emptyList()
                val payload = (requested.take(19) + listOf(program.memory, if (name == "open") prefs.getString("data", "") else "") + requested.drop(19) + extra + suffix)
                    .joinToString("\t") { it.toString().take(1024).replace('\t', ' ').replace('\n', ' ') }
                val fresh = api?.snapshot
                program.lastEvent = name
                val start = SystemClock.uptimeMillis()
                val lines = link.step(if (fresh == null || sent == fresh) payload else payload + "\n" + fresh)
                program.lastCostMs = SystemClock.uptimeMillis() - start
                sent = fresh
                ensureActive()
                if (!valid()) break
                var user = !program.logic && name != "open" && name != "timer" && name != "track" && name != "lyrics" &&
                    SystemClock.uptimeMillis() - event.at < 750
                val canEdit = user
                val changes = mutableListOf<List<String>>()
                val drawing = mutableListOf<ScriptMark>()
                var redraw = false
                for (line in lines.lineSequence().filter { it.isNotEmpty() }) {
                    val fields = line.split('\t')
                    val op = fields.first()
                    val arg = fields.getOrNull(1).orEmpty()
                    when (op) {
                        "prefSet", "prefReset" -> if (canEdit && api != null) changes += fields
                        "var" -> if (!variable(arg, fields[2])) program.warning = "变量未声明或类型不匹配：$arg"
                        "timer" -> {
                            timer?.cancel()
                            val ms = arg.toLong()
                            if (ms > 0) timer = launch { delay(ms.coerceIn(16L, 600000L)); inbox.send(ScriptEvent("timer")) }
                        }
                        "memory" -> program.memory = arg.take(1024)
                        "save" -> if (user && SystemClock.uptimeMillis() - lastWrite >= 1000) {
                            lastWrite = SystemClock.uptimeMillis()
                            prefs.edit().putString("data", arg.take(1024)).apply()
                        }
                        "clear" -> { drawing.clear(); redraw = true }
                        "rect", "oval", "text", "line", "path", "bezier" -> { drawing += scriptMark(fields); redraw = true }
                        "mode", "back", "cursor", "reset" -> apply(op, arg)
                        "push", "action", "row", "seek" -> if (user) {
                            user = false
                            apply(op, arg)
                        }
                        else -> error("未知脚本指令")
                    }
                }
                if (changes.isNotEmpty() && store != null) {
                    if (!api.commit(store, changes)) sent = null
                }
                if (redraw) marks = drawing
                if (name == "open") { opened = true; program.diagnostic = "运行中" }
                event = select {
                    trackEvents.onReceive { it }
                    playbackEvents.onReceive { it }
                    inbox.onReceive { it }
                    if (transfer != null) lyricEvents.onReceive { ScriptEvent("lyrics") }
                    if (frames != null) frames.onReceive { ScriptEvent("frame") }
                }
            }
        } finally {
            program.diagnostic = "已停止"
            timer?.cancel()
            link.close()
        }
    }
}

@Composable
internal fun rememberScriptSession(program: ScriptProgram, enabled: Boolean): ScriptSession? {
    val app = LocalContext.current.applicationContext
    val life by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = enabled && life.isAtLeast(Lifecycle.State.RESUMED)
    val session = remember(program, active) { ScriptSession(program) }
    LaunchedEffect(session) {
        if (active) try { session.run(app, program) }
        catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            program.diagnostic = if (failure is ScriptExecutionFailure) {
                val line = failure.line - program.lineOffset
                (if (failure.opening) "编译或初始化失败" else "执行失败或超时") + if (line > 0) "，入口第 $line 行" else ""
            } else "运行失败：" + failure.javaClass.simpleName
            session.failed = true
            android.util.Log.w("MSCS", "脚本已回退到静态布局：" + failure.javaClass.simpleName)
        }
    }
    return session.takeIf { active && !it.failed }
}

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

private data class ScriptEvent(val name: String, val at: Long = SystemClock.uptimeMillis())
internal class ScriptSession {
    private val inbox = Channel<ScriptEvent>(32)
    var failed by mutableStateOf(false)
    var opened by mutableStateOf(false)
    var marks by mutableStateOf(emptyList<ScriptMark>())
    var snapshot: (String) -> List<Any> = { emptyList() }
    var apply: (String, String) -> Unit = { _, _ -> }
    var variable: (String, String) -> Unit = { _, _ -> }
    var valid: () -> Boolean = { false }
    fun input(name: String) { inbox.trySend(ScriptEvent(name)) }

    suspend fun run(context: Context, program: ScriptProgram) = coroutineScope {
        val link = ScriptLink(context)
        var timer: Job? = null
        var lastWrite = -1000L
        val prefs = withContext(Dispatchers.IO) { context.getSharedPreferences(program.store, Context.MODE_PRIVATE) }
        try {
            val api = program.settings
            val store = api?.let { createMscsValueStore(mscsPreferences(context)) }
            var sent: String? = null
            link.open(program.source)
            var event = ScriptEvent("open")
            while (isActive && valid()) {
                val name = event.name
                val requested = snapshot(name)
                val payload = (requested.take(19) + listOf(program.memory, if (name == "open") prefs.getString("data", "") else "") + requested.drop(19))
                    .joinToString("\t") { it.toString().take(1024).replace('\t', ' ').replace('\n', ' ') }
                val fresh = api?.snapshot
                val lines = link.step(if (fresh == null || sent == fresh) payload else payload + "\n" + fresh)
                sent = fresh
                ensureActive()
                if (!valid()) break
                var user = name != "open" && name != "timer" && name != "track" &&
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
                        "var" -> variable(arg, fields[2])
                        "timer" -> {
                            timer?.cancel()
                            val ms = arg.toLong()
                            if (ms > 0) timer = launch { delay(ms.coerceIn(16L, 600000L)); input("timer") }
                        }
                        "memory" -> program.memory = arg.take(1024)
                        "save" -> if (user && SystemClock.uptimeMillis() - lastWrite >= 1000) {
                            lastWrite = SystemClock.uptimeMillis()
                            prefs.edit().putString("data", arg.take(1024)).apply()
                        }
                        "clear" -> { drawing.clear(); redraw = true }
                        "rect", "oval", "text" -> { drawing += scriptMark(fields); redraw = true }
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
                if (name == "open") opened = true
                event = inbox.receive()
            }
        } finally {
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
    val session = remember(program, active) { ScriptSession() }
    LaunchedEffect(session) {
        if (active) try { session.run(app, program) }
        catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            session.failed = true
            android.util.Log.w("MSCS", "脚本已回退到静态布局：" + failure.javaClass.simpleName)
        }
    }
    return session.takeIf { active && !it.failed }
}

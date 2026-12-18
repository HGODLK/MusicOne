package com.musicone.playerstyle

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class ScriptProcessTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun session(source: String, block: suspend (ScriptLink) -> Unit) = runBlocking {
        val link = ScriptLink(instrumentation.targetContext)
        try {
            link.open(source.encodeToByteArray())
            block(link)
        } finally { link.close() }
    }

    @Test fun namedEventsKeepLocalState() {
        val source = namedScriptInput("""
            return function(e)
                e.state.count = (e.state.count or 0) + 1
                e.setVariable("label", e.player.title .. ":" .. e.state.count .. ":" .. e.type)
            end
        """.trimIndent().encodeToByteArray())
        session(source.decodeToString()) { link ->
            val fields = MutableList(39) { "" }
            fields[14] = "测试"
            fields[0] = "open"
            assertTrue(link.step(fields.joinToString("\t")).contains("var\tlabel\t测试:1:open"))
            fields[0] = "track"
            assertTrue(link.step(fields.joinToString("\t")).contains("var\tlabel\t测试:2:track"))
        }
    }

    @Test fun offlineClassic() {
        val source = instrumentation.context.assets.open("scripts/main.luau").bufferedReader().use { it.readText() }
        session(source) { link ->
            suspend fun send(event: String, page: String = "", action: String = "", mode: String = "playing") =
                link.step(listOf(event, page, mode, 1, 6, action, "", "", 1, 1000, 60000, 30000, 1800, 4,
                    "歌曲", "歌手", true, 0, 0, "", "7").joinToString("\t"))
            assertTrue(send("open").contains("timer\t0"))
            assertTrue(send("nav:menu").contains("reset\tmain"))
            assertTrue(send("nav:next", "main").contains("cursor\t2"))
            assertTrue(send("nav:select", "main", "push:music").contains("push\tmusic"))
            assertTrue(send("nav:next", mode = "seek").contains("seek\t5000"))
            assertTrue(send("nav:select", "main", "event:stars").contains("最高 7"))
            assertTrue(send("nav:select").contains("timer\t33"))
            repeat(50) { assertTrue(send("timer").contains("rect")) }
            assertTrue(send("nav:menu").contains("clear"))
        }
    }

    @Test fun wheelGamesAndQuiz() {
        val source = instrumentation.context.assets.open("scripts/main.luau").bufferedReader().use { it.readText() }
        session(source) { link ->
            var memory = ""
            var cursor = 0
            var now = 0L
            suspend fun send(event: String, item: String = "", page: String = "games", title: String = "当前曲"): String {
                val result = link.step(listOf(event, page, "playing", cursor, 3, item, "歌曲$cursor", "", 2,
                    1000, 60000, 30000, 1800, 4, title, "歌手", true, 0, now, memory, "").joinToString("\t"))
                val commands = result.lines().filter { it.isNotEmpty() }
                assertTrue(commands.size <= 128)
                for (command in commands) {
                    val args = command.split('\t')
                    when (args.first()) {
                        "memory" -> memory = args[1].also { assertTrue(it.length <= 1024) }
                        "rect", "text", "oval" -> scriptMark(args)
                        "cursor" -> cursor = args[1].toInt()
                        "row", "action", "seek", "push" -> assertTrue(event == "nav:select")
                    }
                }
                return result
            }
            send("open")
            for (id in listOf("brick", "cards", "maze", "space", "stars", "snake")) {
                assertTrue(send("nav:select", "event:$id").contains("中心键开始"))
                assertTrue(send("nav:select").contains("phase=run"))
                send("nav:next")
                send("nav:previous")
                if (id in listOf("space", "maze", "cards")) send("nav:select")
                assertTrue(send("tap:0.5:0.5").contains("已暂停"))
                assertTrue(send("open").contains("已暂停"))
                send("nav:select")
                repeat(100) {
                    if (id == "space" && it % 8 == 0) send("nav:select")
                    if (id == "cards" || id == "maze") {
                        if (it % 2 == 0) send("nav:next") else send("nav:select")
                    } else send("timer")
                }
                assertTrue(send("nav:menu").contains("clear"))
                assertEquals("", memory)
            }
            assertTrue(send("nav:select", "event:quiz").contains("push\tqueue"))
            repeat(5) { send("timer", page = "queue") }
            val answer = "歌曲$cursor"
            assertTrue(send("nav:select", page = "queue").contains("row"))
            assertTrue(send("timer", page = "", title = answer).contains("滚轮选歌"))
            now = 16000L
            assertTrue(send("timer", page = "", title = answer).contains("时间到"))
            assertTrue(send("nav:menu", page = "").contains("reset\tgames"))
        }
    }

    @Test fun lcdSettings() {
        val assets = instrumentation.context.assets
        val source = assets.open("scripts/main.luau").use { it.readBytes() }
        val manifest = org.json.JSONObject(assets.open("manifest.json").bufferedReader().use { it.readText() })
        val defs = parseMscsSettings(manifest)
        val api = ScriptSettings("classic", defs)
        var stored: String? = null
        val store = MscsValueStore({ stored }) { _, v -> stored = v }
        api.refresh(store.read("classic", defs))
        session(scriptWithSettings(source).decodeToString()) { link ->
            suspend fun send(key: String, item: String = ""): String {
                val input = listOf(key, if (item.isEmpty()) "settings" else "main", "playing", 0, 4, item,
                    "", "", 2, 1000, 60000, 0, 1800, 4, "歌曲", "歌手", true, 0, 0, "", "") +
                    List(17) { 0 } + "LIST"
                val output = link.step(input.joinToString("\t") + "\n" + api.snapshot)
                val changes = mutableListOf<List<String>>()
                for (line in output.lines().filter(String::isNotBlank)) {
                    val args = line.split('\t')
                    when (args.first()) {
                        "prefSet","prefReset" -> changes.add(args)
                        "rect","text","oval" -> scriptMark(args)
                        "row" -> fail("设置不应打开宿主面板")
                    }
                }
                if (changes.isNotEmpty()) {
                    assertEquals("nav:select",key)
                    assertTrue(api.commit(store,changes))
                }
                return output
            }
            send("open","start")
            assertTrue(send("nav:select","push:settings").contains("滚轮灵敏度"))
            send("nav:select")
            assertFalse(store.read("classic",defs)["resume"] as Boolean)
            assertTrue(send("timer").contains("60000"))
            send("nav:next")
            send("nav:select")
            send("nav:next")
            send("nav:menu")
            assertEquals(19f,store.read("classic",defs)["step"])
            for (key in listOf("step","paper","accent","idleSeconds")) {
                val old = store.read("classic",defs)[key]
                send("nav:select")
                send("nav:next")
                send("nav:select")
                assertNotEquals(old,store.read("classic",defs)[key])
                send("timer")
                send("nav:next")
            }
            assertTrue(send("nav:select").contains("action\tplayMode"))
            send("timer")
            repeat(3) { send("nav:next") }
            send("nav:select")
            send("nav:next")
            send("nav:select")
            assertEquals(defs.associate { it.key to it.defaultValue },store.read("classic",defs))
            send("timer")
            assertTrue(send("nav:menu").contains("back"))
        }
    }

    @Test fun settingsSessionChecksInputAndPersists() = runBlocking {
        val app = instrumentation.targetContext
        val style = "test.lcd.preferences"
        val prefs = mscsPreferences(app)
        val defs = listOf(MscsSettingDefinition("angle","角度",MscsSettingType.SLIDER,19f,12f,36f))
        val api = ScriptSettings(style,defs)
        val store = createMscsValueStore(prefs)
        val source = """
            return function(raw)
                local event=string.split(raw,"\t")[1]
                if event=="open" then
                    settings.set("angle", 12)
                    emit("timer", 20)
                elseif event=="timer" then
                    settings.set("angle", 13)
                elseif event=="nav:select" then
                    settings.set("angle", 27)
                end
                emit("var","result",settings.get("angle"))
            end
        """.trimIndent()
        val results = Channel<String>(10)
        val session = ScriptSession()
        session.valid = { true }
        session.snapshot = { listOf(it) }
        session.variable = { _, value -> results.trySend(value) }
        prefs.edit().remove(mscsStorageKey(style)).apply()
        api.refresh(store.read(style,defs))
        val worker = launch { session.run(app,ScriptProgram(source.encodeToByteArray(),style,api)) }
        try {
            withTimeout(7000) {
                assertEquals("19",results.receive())
                assertEquals("19",results.receive())
                session.input("nav:select")
                assertEquals("19",results.receive())
                session.input("track")
                assertEquals("27",results.receive())
                assertEquals(27f,store.read(style,defs)["angle"])
            }
        } finally {
            worker.cancelAndJoin()
            prefs.edit().remove(mscsStorageKey(style)).apply()
        }
    }

    @Test fun restrictedLibrariesAndBudget() {
        session("return function(s) assert(not os and not debug and not require and not loadstring and not io); emit('text',s) end") {
            assertEquals("text\t音乐\n", it.step("音乐"))
        }
        session("return function() while true do end end") { link ->
            assertTrue(runCatching { link.step("open") }.isFailure)
        }
        session("return function() emit('clear') end") { assertEquals("clear\n", it.step("open")) }
    }
}

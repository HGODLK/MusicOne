package com.musicone.playerstyle

import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import org.json.JSONObject

internal const val MSCS_LYRICS_STATE = "lyrics"
private const val MSCS_IDLE_DEFAULT_MS = 5_000L

/** 播放页自己的开关状态；playing、favorite 由宿主在组合时传入，不在这里保存。 */
@Stable
internal class MscsPageState(definitions: List<MscsStateDefinition>, private val idleAfterMs: Long?,
    private val read: () -> String?, private val write: (String) -> Unit) {
    private val definitions = (definitions.associateBy { it.key }).let {
        if (MSCS_LYRICS_STATE in it) it else it + (MSCS_LYRICS_STATE to MscsStateDefinition(MSCS_LYRICS_STATE, default = false, remember = false))
    }
    private val switches = mutableStateMapOf<String, Boolean>()
    private var touches by mutableIntStateOf(0)
    /** 触碰计数，供布局级闲置触发重新计时。 */
    val touchCount get() = touches
    private var idle by mutableStateOf(false)
    val idling get() = idle
    var travel by mutableStateOf<MscsTravel?>(null)
        private set
    private val panels = mutableStateMapOf<String, Int>()
    private var order = 0

    private var scope: CoroutineScope? = null
    private var settling: Job? = null

    /** 页面在场时由它的作用域跑收尾；离场时把没走完的开合直接定到终点。 */
    fun attach(owner: CoroutineScope) { scope = owner }

    fun detach(owner: CoroutineScope) {
        if (scope !== owner) return
        scope = null
        settling?.cancel()
        travel?.let { current ->
            if (current.release == null) current.settle(current.original)
            current.release?.let { commit(current, it) }
        }
    }

    fun begin(spec: MscsDragSpec, distance: Float, density: Float, stacked: Boolean = false): MscsTravel {
        val previous = travel?.takeIf { it.spec.state == spec.state }
        settling?.cancel()
        // 换成拖另一个开关时，上一个先落到它已经决定的一边。
        travel?.takeIf { it !== previous }?.let { old -> old.release?.let { commit(old, it) } }
        val on = isOn(spec.state)
        val start = previous?.motion ?: if (on) 1f else 0f
        return MscsTravel(spec, on, distance, density, start, previous?.lyricsMotion ?: start, stacked, ::settle).also { travel = it }
    }

    private fun settle(current: MscsTravel, end: MscsRelease) {
        val owner = scope ?: return
        settling?.cancel()
        settling = owner.launch(start = CoroutineStart.UNDISPATCHED) {
            current.run(end)
            commit(current, end)
        }
    }

    fun commit(current: MscsTravel, end: MscsRelease) {
        if (travel !== current || current.release !== end) return
        travel = null
        set(current.spec.state, end.open)
    }

    /** lyrics 为假表示眼前这份布局不随歌词变化：竖屏打开的歌词页转到横屏后看不见，返回和下拉不该先去收它。 */
    fun topPanel(draggable: Set<String>, lyrics: Boolean = true): String? = travel?.spec?.state ?: panels.keys
        .filter { if (it == MSCS_LYRICS_STATE) lyrics else it in draggable }.maxByOrNull { panels.getValue(it) }
        ?: MSCS_LYRICS_STATE.takeIf { lyrics && closesLyricsFirst }

    init {
        val stored = runCatching { JSONObject(read().orEmpty()) }.getOrNull()
        this.definitions.values.forEach {
            switches[it.key] = if (it.remember) stored?.optBoolean(it.key, it.default) ?: it.default else it.default
        }
    }

    fun active(playing: Boolean, favorite: Boolean, flags: Set<String> = emptySet()): Set<String> = buildSet {
        add(if (playing) "playing" else "paused")
        if (favorite) add("favorite")
        if (idle) add("idle")
        // 清单自己声明了同名开关时，以清单为准。
        flags.filterTo(this) { it !in definitions }
        switches.forEach { (key, on) -> if (on) add(key) }
    }

    /** 从当前状态再走一步会到的状态：每个页面开关各拨一次，加上播放、闲置与手指状态的变化。 */
    fun nextStates(now: Set<String>, mentioned: Set<String> = emptySet()): List<Set<String>> = buildList {
        fun flip(key: String) = if (key in now) now - key else now + key
        add(flip("idle"))
        add(if ("playing" in now) now - "playing" + "paused" else now - "paused" + "playing")
        for (flag in listOf("seeking", "volumeChanging")) if (flag in mentioned) add(flip(flag))
        definitions.keys.take(6).forEach { add(flip(it)) }
    }.distinct()

    fun isOn(key: String) = switches[key] == true

    fun set(key: String, on: Boolean) {
        val definition = definitions[key] ?: return
        travel?.takeIf { it.spec.state == key }?.let { it.settle(on); return }
        if (switches[key] == on) return
        switches[key] = on
        if (on && !definition.default) panels[key] = ++order else panels.remove(key)
        if (definition.remember) write(JSONObject().apply {
            definitions.values.filter { it.remember }.forEach { put(it.key, isOn(it.key)) }
        }.toString())
    }

    fun toggle(key: String) = set(key, !(travel?.takeIf { it.spec.state == key }?.release?.open ?: isOn(key)))

    /** 歌词不是一打开就展开时，返回键先收歌词再关页面。 */
    val closesLyricsFirst get() = isOn(MSCS_LYRICS_STATE) && definitions.getValue(MSCS_LYRICS_STATE).default.not()

    /** 播放页关上后，不记忆的开关回到默认值，下次打开是作者设定的样子。 */
    fun reset() {
        settling?.cancel()
        travel = null
        panels.clear()
        idle = false
        definitions.values.filterNot { it.remember }.forEach { switches[it.key] = it.default }
    }

    fun touched() { touches++; idle = false }

    /** 页面能操作时才开始计时；手指碰到页面任何位置都重新计时。 */
    @Composable
    fun DriveIdle(interactive: Boolean) {
        if (idleAfterMs == null) return
        LaunchedEffect(interactive, touches) {
            if (!interactive) { idle = false; return@LaunchedEffect }
            delay(idleAfterMs)
            idle = true
        }
    }
}

/** 布局里真正用到的宿主状态；没用到的状态变化时，页面不重新解析。 */
internal fun mscsMentionedStates(pack: MscsPackage): Set<String> {
    val text = buildString {
        append(pack.manifest)
        pack.assets.forEach { (path, bytes) -> if (path.startsWith("layouts/")) append(bytes.decodeToString()) }
    }
    return (MSCS_HOST_STATES + MSCS_HOST_FLAGS).filterTo(HashSet()) { it in text }
}

/** 没用到闲置状态的播放器不计时，也不会因此重新排版。 */
internal fun mscsIdleAfter(pack: MscsPackage): Long? {
    val mentioned = pack.manifest.toString().contains("idle") || pack.assets.any { (path, bytes) ->
        path.startsWith("layouts/") && bytes.decodeToString().contains("idle") }
    return if (!mentioned) null else pack.manifest.optDouble("idleAfter").takeIf { it.isFinite() }?.toLong() ?: MSCS_IDLE_DEFAULT_MS
}

internal fun createMscsPageState(pack: MscsPackage, styleKey: String, preferences: SharedPreferences): MscsPageState {
    val key = "states:$styleKey"
    return MscsPageState(parseMscsStateDefinitions(pack.manifest), mscsIdleAfter(pack),
        { preferences.getString(key, null) }, { preferences.edit().putString(key, it).apply() })
}

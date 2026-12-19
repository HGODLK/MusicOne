package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * 布局级闲置触发：页面无人触碰满一段时间后依次执行操作，碰一下页面重新计时。
 * 宿主只负责计时，到点做什么（回播放界面、点亮遮罩变量、收起面板）全由作品写。
 */
internal data class MscsIdleAction(val afterMs: Long, val actions: List<MscsAction>)

private const val MAX_IDLE_ACTIONS = 8
private val idleKeys = setOf("after", "afterSeconds", "do")

internal fun validateMscsIdleActions(layout: JSONObject, label: String, settings: Map<String, JSONObject>) {
    val raw = layout.opt("onIdle") ?: return
    require(raw is JSONArray && raw.length() in 1..MAX_IDLE_ACTIONS) { "$label.onIdle 需要 1～$MAX_IDLE_ACTIONS 项" }
    repeat(raw.length()) { index ->
        val item = raw.optJSONObject(index) ?: throw IllegalArgumentException("$label.onIdle[$index] 必须是对象")
        val name = "$label.onIdle[$index]"
        item.keys().forEach { require(it in idleKeys) { "$name 不支持 $it" } }
        require(item.has("after") != item.has("afterSeconds")) { "$name 需要 after（毫秒）或 afterSeconds 二选一" }
        val time = item.opt("after") ?: item.opt("afterSeconds")
        require(time is Number || time is String && parseMscsSettingBinding(time) in settings) { "$name 的时长需要数字或滑块设置" }
        val actions = when (val value = item.opt("do")) {
            is String -> listOf(value)
            is JSONArray -> List(value.length()) { value.getString(it) }
            else -> throw IllegalArgumentException("$name.do 需要操作或操作数组")
        }
        require(actions.size in 1..8) { "$name.do 最多 8 个操作" }
        actions.forEach { requireNotNull(parseMscsAction(it)) { "$name.do 操作无效 $it" } }
    }
}

/** 时长为 0 或负数的一项视为关闭，便于用滑块设置“0 表示不启用”。 */
internal fun parseMscsIdleActions(layout: JSONObject?, values: Map<String, Any>): List<MscsIdleAction> {
    val raw = layout?.optJSONArray("onIdle") ?: return emptyList()
    return List(raw.length()) { raw.getJSONObject(it) }.mapNotNull { item ->
        val seconds = item.has("afterSeconds")
        val time = resolveMscsFloat(item.opt(if (seconds) "afterSeconds" else "after"), values) ?: return@mapNotNull null
        val ms = (if (seconds) time * 1000f else time).toLong()
        if (ms <= 0L) return@mapNotNull null
        val actions = when (val value = item.opt("do")) {
            is String -> listOf(value)
            is JSONArray -> List(value.length()) { value.getString(it) }
            else -> emptyList()
        }.mapNotNull(::parseMscsAction)
        MscsIdleAction(ms.coerceIn(500L, 3_600_000L), actions)
    }.sortedBy { it.afterMs }
}

/** 每次触碰都重新开始一轮：按时长先后各执行一次。 */
@Composable
internal fun MscsIdleActionsDriver(env: MscsEnvironment, actions: List<MscsIdleAction>, enabled: Boolean) {
    if (actions.isEmpty()) return
    val touches = env.runtime.page.touchCount
    LaunchedEffect(env, actions, enabled, touches) {
        if (!enabled) return@LaunchedEffect
        var elapsed = 0L
        for (item in actions) {
            delay(item.afterMs - elapsed)
            elapsed = item.afterMs
            env.perform(item.actions, null)
        }
    }
}

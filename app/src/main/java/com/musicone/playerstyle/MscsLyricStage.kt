package com.musicone.playerstyle

import androidx.compose.ui.graphics.Color
import com.musicone.*
import com.musicone.playerpage.*
import org.json.JSONArray
import org.json.JSONObject

internal val stageSources = listOf("@line.singerIndex", "@line.singerCount", "@line.chorus", "@line.background",
    "@gap.active", "@gap.progress", "@gap.duration", "@gap.remaining", "@gap.intro",
    "@line.enter", "@line.focus", "@line.leave", "@line.progress", "@line.elapsed", "@line.remaining", "@line.duration", "@gap.elapsed")

private val stageNumbers = mapOf("gapMs" to 0..60000, "enterMs" to 1..3000, "leaveMs" to 1..3000,
    "lift" to -24..24, "focusScale" to 0..2, "inactive" to 0..1, "translationDelay" to 0..3000,
    "translationDim" to 0..1, "backingScale" to 0..1, "dots" to 1..8, "dotSize" to 2..24)

internal fun validateStageFields(o: JSONObject, scope: MscsExtendedScope, type: String) {
    if (!o.has("lyricStage") && !o.has("textGlow") && !o.optString("text").contains("{@line.singer}")) return
    require(scope.croissant && scope.version == 2) { "歌词舞台和文字辉光需要可颂 V2" }
    fun glows(list: JSONArray) {
        require(list.length() in 1..3)
        repeat(list.length()) { i ->
            val g = list.getJSONObject(i)
            require(g.opt("radius") is Number && g.getDouble("radius") in 0.5..32.0)
            require(!g.has("strength") || g.opt("strength") is Number && g.getDouble("strength") in 0.0..1.0)
            if (g.has("color")) validateMscsColorField(g, "color", "textGlow", scope.settings)
            val source = g.optString("from", "")
            require(source.isEmpty() || source in stageSources || source.startsWith("@audio.") && mscsSignalSupported(source))
        }
    }
    if (o.has("textGlow")) {
        require(type in MSCS_TEXT_TYPES || type == "lyrics")
        glows(o.getJSONArray("textGlow"))
    }
    if (!o.has("lyricStage")) return
    require(type == "lyrics")
    val s = o.getJSONObject("lyricStage")
    stageNumbers.forEach { (key, range) ->
        if (s.has(key)) require(s.get(key) is Number && s.getDouble(key) in range.first.toDouble()..range.last.toDouble()) { "lyricStage.$key 超出范围" }
    }
    for (key in listOf("roles", "hideCredits", "showNames")) if (s.has(key))
        require(s.get(key) is Boolean || parseMscsSettingBinding(s.optString(key)) in scope.settings)
    require(s.optString("chorusAlign", "center") in listOf("left", "center", "right"))
    if (s.has("colors")) {
        val colors = s.getJSONArray("colors")
        require(colors.length() in 1..16)
        repeat(colors.length()) { validateMscsColorField(JSONObject().put("color", colors.get(it)), "color", "lyricStage", scope.settings) }
    }
    if (s.has("translationGlow")) glows(s.getJSONArray("translationGlow"))
}

internal fun readGlows(raw: JSONArray?, values: Map<String, Any>): List<InkGlow> =
    List(raw?.length() ?: 0) { i ->
        val g = requireNotNull(raw).getJSONObject(i)
        InkGlow(g.getDouble("radius").toFloat(), parseMscsColor(g.opt("color"), values) ?: Color.White,
            g.optDouble("strength", .25).toFloat(), g.optString("from", ""))
    }

internal fun readStage(s: JSONObject, values: Map<String, Any>): StageStyle {
    fun flag(key: String) = (resolveMscsFloat(s.opt(key), values) ?: 0f) > 0f
    fun num(key: String, default: Double = 1.0) = s.optDouble(key, default).toFloat()
    val colors = s.optJSONArray("colors")
    return StageStyle(flag("roles"), flag("hideCredits"), flag("showNames"),
        s.optLong("gapMs", 0).let { if (it > 0) it.coerceAtLeast(1000) else 0 },
        s.optInt("enterMs", 240), s.optInt("leaveMs", 360), num("lift", 0.0), num("focusScale").coerceAtLeast(.5f),
        num("inactive"), s.optInt("translationDelay", 0), num("translationDim"), num("backingScale").coerceAtLeast(.5f),
        s.optInt("dots", 3), num("dotSize", 8.0),
        List(colors?.length() ?: 0) { parseMscsColor(colors?.opt(it), values) ?: Color.White },
        readGlows(s.optJSONArray("translationGlow"), values),
        LyricRowAlign.valueOf(s.optString("chorusAlign", "center").uppercase()))
}

/** 输出信号按时间二分定位，只有换歌或切换样式才重建时间线。 */
internal class StageFeed(val style: StageStyle, val lyrics: () -> PlayerLyrics?, val clock: () -> Long) {
    private var source: List<PlayerLyricLine>? = null
    private var display: StagedLyrics? = null
    private fun lines(data: PlayerLyrics): StagedLyrics {
        if (data.lines !== source) {
            source = data.lines
            display = stageLyrics(data.lines.map { line ->
                TimedLyric(line.timeMs, line.text, words = line.words.map { LyricWord(it.startMs, it.endMs, it.text) })
            }, style)
        }
        return requireNotNull(display)
    }
    fun singer(): String {
        val data = lyrics()?.takeIf { it.state == PlayerLyricsState.READY } ?: return ""
        return lines(data).at(clock() + data.lineLeadMs)?.voice?.name.orEmpty()
    }
    fun value(key: String): Float {
        val data = lyrics()?.takeIf { it.state == PlayerLyricsState.READY } ?: return 0f
        val now = clock() + data.lineLeadMs
        val list = lines(data)
        val cue = list.at(now) ?: return 0f
        val gap = cue.gap && now < cue.end
        fun bit(on: Boolean) = if (on) 1f else 0f
        return when (key) {
            "@line.singerIndex" -> cue.voice.index.coerceAtLeast(0).toFloat()
            "@line.singerCount" -> cue.voice.count.toFloat()
            "@line.chorus" -> bit(cue.voice.chorus)
            "@line.background" -> bit(cue.backing)
            "@gap.active" -> bit(gap)
            "@gap.progress" -> if (gap) cue.progress(now) else 0f
            "@gap.duration" -> if (gap) (cue.end - cue.start).toFloat() else 0f
            "@gap.remaining" -> if (gap) (cue.end - now).toFloat() else 0f
            "@gap.intro" -> bit(gap && cue.intro)
            "@line.enter" -> list.at(cue.end)?.takeIf { it.start == cue.end }?.enter(now, style) ?: 0f
            "@line.leave" -> list.at(cue.start - 1)?.leave(now, style) ?: 0f
            "@line.focus" -> cue.focus(now, style)
            "@line.progress" -> cue.progress(now)
            "@line.elapsed" -> (now - cue.start).toFloat()
            "@line.remaining" -> (cue.end - now).toFloat()
            "@line.duration" -> (cue.end - cue.start).toFloat()
            "@gap.elapsed" -> if (gap) (now - cue.start).toFloat() else 0f
            else -> 0f
        }
    }
}

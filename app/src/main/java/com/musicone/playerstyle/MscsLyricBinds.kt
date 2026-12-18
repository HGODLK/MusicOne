package com.musicone.playerstyle

import com.musicone.LyricBindCurve
import com.musicone.LyricLineBind
import com.musicone.LyricLineMotionStyle
import com.musicone.LyricLineProperty
import com.musicone.LyricLineSignal
import com.musicone.LyricWordBind
import com.musicone.LyricWordBindings
import com.musicone.LyricWordProperty
import com.musicone.LyricWordSignal
import com.musicone.PlayerOverscrollStyle
import org.json.JSONArray
import org.json.JSONObject
import com.musicone.LYRIC_WAVE_PAUSE_MS

private const val MSCS_MAX_BIND_POINTS = 16
private const val MSCS_MAX_WORD_FACTORS = 4
private const val MSCS_MAX_WORD_OVERLAP = 3.0
private val MSCS_OVERSCROLL_NUMBERS = linkedMapOf(
    "stretch" to 0.0..1.0, "follow" to 0.1..50.0, "stiffness" to 10.0..3000.0, "damping" to 0.1..2.0)

/** 歌词元素的 wordBind（逐字）与 lineBind（自动换句时逐行）。 */
internal fun validateMscsLyricBinds(element: JSONObject, label: String, timed: Boolean = false) {
    if (hasMscsValue(element, "wordBind")) mscsGuard {
        val name = "$label.wordBind"
        val raw = element.get("wordBind")
        require(raw is JSONObject) { "$name 必须是对象" }
        raw.keys().asSequence().toList().forEach { key ->
            mscsGuard { when (key) {
                "pivot" -> require(numbers(raw.opt(key))?.size == 2) { "$name.pivot 必须是两个数字" }
                "split" -> require(raw.opt(key) in listOf("range", "char")) { "$name.split 只能是 range 或 char" }
                "bridgeMs" -> {
                    val ms = (raw.opt(key) as? Number)?.toDouble()
                    require(timed && ms != null && ms in 0.0..LYRIC_WAVE_PAUSE_MS.toDouble() && ms % 1.0 == 0.0) {
                        "$name.bridgeMs 需要可颂 V2，取值为 0～$LYRIC_WAVE_PAUSE_MS 的整数" }
                    require(ms == 0.0 || raw.optDouble("overlap", 0.0) > 0.0) { "$name.bridgeMs 需要启用 overlap" }
                }
                "overlap" -> require((raw.opt(key) as? Number)?.toDouble()?.let { it in 0.0..MSCS_MAX_WORD_OVERLAP } == true) {
                    "$name.overlap 需要在 0～${MSCS_MAX_WORD_OVERLAP.toInt()} 之间" }
                else -> {
                    require(LyricWordProperty.of(key) != null) { "$name 不支持的属性：$key" }
                    val factors = raw.opt(key)
                    require(factors !is JSONArray || factors.length() in 1..MSCS_MAX_WORD_FACTORS) {
                        "$name.$key 写成数组时需要 1～$MSCS_MAX_WORD_FACTORS 项" }
                    factors(factors).forEach { bind ->
                        val source = bindSource(bind, "$name.$key")
                        val signal = LyricWordSignal.of(source)
                        require(signal != null) { "$name.$key 不支持的逐字数据：$source" }
                        val relative = signal == LyricWordSignal.ELAPSED || signal == LyricWordSignal.REMAINING
                        require(!relative || timed) { "相对时间绑定需要可颂 V2" }
                        validateCurve(bind as JSONObject, "$name.$key", needsInput = relative || signal == LyricWordSignal.DURATION)
                    }
                }
            } }
        }
    }
    if (hasMscsValue(element, "lineBind")) mscsGuard {
        val name = "$label.lineBind"
        val raw = element.get("lineBind")
        require(raw is JSONObject) { "$name 必须是对象" }
        raw.keys().asSequence().toList().forEach { key ->
            mscsGuard {
                val property = LyricLineProperty.of(key)
                require(property != null) { "$name 不支持的属性：$key" }
                val source = bindSource(raw.opt(key), "$name.$key")
                require(LyricLineSignal.of(source) != null) { "$name.$key 不支持的逐行数据：$source" }
                validateCurve(raw.getJSONObject(key), "$name.$key", needsInput = true)
                require(requireNotNull(numbers(raw.getJSONObject(key).opt("range"))).all { it in property.allowed }) {
                    "$name.$key.range 需要在 ${property.allowed.start}～${property.allowed.endInclusive} 之间" }
            }
        }
    }
}

internal fun parseMscsWordBinds(element: JSONObject): LyricWordBindings {
    val raw = element.optJSONObject("wordBind") ?: return LyricWordBindings.None
    val pivot = numbers(raw.opt("pivot"))?.takeIf { it.size == 2 }
    return LyricWordBindings(raw.keys().asSequence().toList().flatMap { name ->
        val property = LyricWordProperty.of(name) ?: return@flatMap emptyList()
        factors(raw.opt(name)).mapNotNull { item ->
            val bind = item as? JSONObject ?: return@mapNotNull null
            LyricWordBind(property, LyricWordSignal.of(bind.optString("from")) ?: return@mapNotNull null,
                parseCurve(bind) ?: return@mapNotNull null)
        }
    }, pivot?.get(0), pivot?.get(1), raw.optString("split") == "char",
        (raw.opt("overlap") as? Number)?.toFloat() ?: 0f, raw.optLong("bridgeMs", 0L))
}

internal fun parseMscsLineBinds(element: JSONObject): LyricLineMotionStyle? {
    val raw = element.optJSONObject("lineBind") ?: return null
    return raw.keys().asSequence().toList().mapNotNull { name ->
        val bind = raw.optJSONObject(name) ?: return@mapNotNull null
        LyricLineBind(LyricLineProperty.of(name) ?: return@mapNotNull null,
            LyricLineSignal.of(bind.optString("from")) ?: return@mapNotNull null,
            parseCurve(bind) ?: return@mapNotNull null)
    }.takeIf { it.isNotEmpty() }?.let(::LyricLineMotionStyle)
}

/** overscroll 可以写 true，也可以写成对象逐项调整。 */
internal fun validateMscsOverscroll(style: JSONObject, label: String, settings: Map<String, JSONObject>) {
    val raw = style.opt("overscroll") as? JSONObject ?: return validateMscsFlag(style, "overscroll", label, settings)
    MSCS_OVERSCROLL_NUMBERS.forEach { (key, range) ->
        clampMscsLayoutNumber(raw, key, range.start, range.endInclusive, "$label.overscroll", null, settings)
    }
}

internal fun parseMscsOverscroll(raw: JSONObject, values: Map<String, Any>): PlayerOverscrollStyle {
    fun number(key: String, fallback: Float): Float = MSCS_OVERSCROLL_NUMBERS.getValue(key).let { range ->
        resolveMscsFloat(raw.optionalValue(key), values)?.coerceIn(range.start.toFloat(), range.endInclusive.toFloat()) ?: fallback }
    val base = PlayerOverscrollStyle()
    return PlayerOverscrollStyle(number("stretch", base.stretch), number("follow", base.follow),
        number("stiffness", base.stiffness), number("damping", base.damping))
}

private fun factors(raw: Any?): List<Any?> =
    if (raw is JSONArray) (0 until raw.length()).map(raw::opt) else listOf(raw)

private fun bindSource(raw: Any?, label: String): String {
    require(raw is JSONObject) { "$label 必须是对象" }
    return requireMscsString(raw, "from", label)
}

private fun numbers(raw: Any?): List<Float>? {
    if (raw !is JSONArray) return null
    val values = (0 until raw.length()).map { (raw.opt(it) as? Number)?.toFloat() ?: return null }
    return values.takeIf { list -> list.all(Float::isFinite) }
}

internal fun validateCurve(bind: JSONObject, label: String, needsInput: Boolean) {
    val range = numbers(bind.opt("range"))
    require(range != null && range.size in 2..MSCS_MAX_BIND_POINTS) { "$label.range 必须是 2～$MSCS_MAX_BIND_POINTS 个数字" }
    if (!hasMscsValue(bind, "in")) {
        require(!needsInput) { "$label 缺少 in" }
        return
    }
    val input = numbers(bind.opt("in"))
    require(input != null && input.size == range.size) { "$label.in 必须和 range 的数字个数相同" }
    require(input.zipWithNext().all { (a, b) -> a < b }) { "$label.in 必须依次变大" }
}

/** 没写 in 时按 0～1 平均分布。 */
internal fun parseCurve(bind: JSONObject): LyricBindCurve? {
    val range = numbers(bind.opt("range"))?.takeIf { it.size >= 2 } ?: return null
    val input = numbers(bind.opt("in")) ?: range.indices.map { it.toFloat() / (range.size - 1) }
    return if (input.size == range.size) LyricBindCurve(input, range) else null
}

package com.musicone.playerstyle

import org.json.JSONObject

/** 弹簧参数的范围，与歌词逐行绑定相同：硬度越大越快，阻尼 1 不晃、越小越弹。 */
internal val MSCS_SPRING_NUMBERS = linkedMapOf("stiffness" to 10.0..3000.0, "damping" to .1..2.0)
/** 离开状态时另写的一套过渡。 */
internal const val MSCS_LEAVE = "leave"

internal fun parseMscsSpring(owner: JSONObject): MscsSpring? {
    val stiffness = resolveMscsFloat(owner.optionalValue("stiffness"), emptyMap())
    val damping = resolveMscsFloat(owner.optionalValue("damping"), emptyMap())
    return if (stiffness == null && damping == null) null else MscsSpring(stiffness, damping)
}

/** 会冲过头的弹簧。 */
internal val MscsSpring?.bouncy get() = (this?.damping ?: 1f) < 1f

/** 硬度、阻尼只认范围内的数字，且不能和时长、缓动混写。 */
internal fun validateMscsSpring(owner: JSONObject, label: String, exclusive: List<String>) {
    val written = MSCS_SPRING_NUMBERS.keys.filter { hasMscsValue(owner, it) }
    if (written.isEmpty()) return
    written.forEach { key ->
        val range = MSCS_SPRING_NUMBERS.getValue(key)
        mscsGuard { require((owner.get(key) as? Number)?.toDouble()?.let { it in range } == true) {
            "$label.$key 必须是 ${range.start}～${range.endInclusive} 的数字" } }
    }
    val mixed = exclusive.firstOrNull { hasMscsValue(owner, it) && !(it == "curve" && owner.opt(it) == "spring") && !(it == "settle" && owner.opt(it) == "spring") }
    mscsGuard { require(mixed == null) { "$label 写了 ${written.joinToString("、")} 就不能再写 $mixed：弹簧自己决定走多久" } }
}

/** leave 只放过渡写法，不能改外观。 */
internal fun validateMscsLeave(owner: JSONObject, label: String, allowed: List<String>, check: (JSONObject, String) -> Unit) {
    if (hasMscsValue(owner, MSCS_LEAVE)) mscsGuard { checkLeave(owner, label, allowed, check) }
}

private fun checkLeave(owner: JSONObject, label: String, allowed: List<String>, check: (JSONObject, String) -> Unit) {
    val leave = owner.get(MSCS_LEAVE)
    require(leave is JSONObject && leave.length() > 0) { "$label.leave 必须是对象，可写 ${allowed.joinToString("、")}" }
    leave.keys().forEach { require(it in allowed) { "$label.leave 不能写 $it，只能写 ${allowed.joinToString("、")}" } }
    check(leave, "$label.leave")
}

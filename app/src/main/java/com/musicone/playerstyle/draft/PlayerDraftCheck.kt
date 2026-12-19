package com.musicone.playerstyle.draft

import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.collectMscsIssues
import com.musicone.playerstyle.isMscsPreset
import com.musicone.playerstyle.validateMscsPreset
import com.musicone.playerstyle.mscsGuard
import com.musicone.playerstyle.validateMscs
import org.json.JSONArray
import org.json.JSONObject

/** 一条检查结果；清单本身的问题没有 [form]，整页字段的问题没有 [element]。 */
internal data class DraftIssue(val form: String?, val element: String?, val field: String?, val text: String) {
    fun json(textKey: String): JSONObject = JSONObject().put("form", form).put("element", element).put("field", field).put(textKey, text)
}

internal class DraftCheck(val errors: List<DraftIssue>, val fixes: List<DraftIssue>, val pack: MscsPackage?) {
    val ok get() = errors.isEmpty()
    fun json(limit: Int = 40): JSONObject = JSONObject().put("ok", ok)
        .put("errors", JSONArray(errors.take(limit).map { it.json("problem") }))
        .apply { if (errors.size > limit) put("moreErrors", errors.size - limit) }
        .put("adjustedNumbers", JSONArray(fixes.take(limit).map { it.json("used") }))
}

/** 按导入规则检查草稿；通过时 [DraftCheck.pack] 是规范化好的包，可以直接渲染。会改写 [pack]，传副本进来。 */
internal fun checkDraft(pack: MscsPackage): DraftCheck {
    if (isMscsPreset(pack.manifest)) {
        // 预设草稿只查预设清单，组件在被播放器引用后随布局一起检查。
        val error = runCatching { validateMscsPreset(pack) }.exceptionOrNull()
        return DraftCheck(listOfNotNull(error?.let { DraftIssue(null, null, null, it.message ?: "预设无效") }), emptyList(),
            pack.takeIf { error == null })
    }
    val written = JSONObject(pack.manifest.toString())
    val log = collectMscsIssues { mscsGuard { validateMscs(pack) } }
    return DraftCheck(log.errors.map { locateIssue(written, it) }, log.fixes.map { locateIssue(written, it) }, pack.takeIf { log.errors.isEmpty() })
}

private val LOCATION = Regex("^布局 (\\w+)((?:\\.[\\w@!&-]+(?:\\[\\d+])?)*)")
private val STEP = Regex("([\\w@!&-]+)(?:\\[(\\d+)])?")

/** 规则给出的是“布局 形态.elements[2].style.color …”，换成形态、元素 id 和字段，省得数下标。 */
private fun locateIssue(manifest: JSONObject, message: String): DraftIssue {
    val match = LOCATION.find(message) ?: return DraftIssue(null, null, null, message)
    val form = match.groupValues[1]
    var node: JSONObject? = manifest.optJSONObject("layouts")?.optJSONObject(form)
    val path = ArrayList<String>()
    val field = ArrayList<String>()
    for (step in STEP.findAll(match.groupValues[2])) {
        val (name, index) = step.destructured
        if (name == "elements" && index.isNotEmpty()) {
            val element = node?.optJSONArray("elements")?.optJSONObject(index.toInt())
            path += element?.optString("id")?.takeIf(String::isNotBlank) ?: "第 ${index.toInt() + 1} 个元素"
            node = element
            field.clear()
        } else {
            if (name == "item") node = node?.optJSONObject("item") else field += step.value
        }
    }
    val rest = message.substring(match.range.last + 1).trim().removePrefix("：").trim()
    return DraftIssue(form, path.joinToString("/").ifEmpty { null }, field.joinToString(".").ifEmpty { null }, rest)
}

package com.musicone.playerstyle.draft

import org.json.JSONArray
import org.json.JSONObject

/** 一次给出整张布局的字数上限，再长就给目录，按元素读。 */
private const val WHOLE_LAYOUT_CHARS = 8_000

/** 草稿概况：除布局外的清单字段，加上每个形态的元素目录。 */
internal fun draftOverview(draft: PlayerDraft): JSONObject {
    val manifest = JSONObject(draft.manifest.toString()).apply { remove("layouts") }
    val forms = JSONObject()
    draftForms(draft.manifest).forEach { forms.put(it, outline(draftLayout(draft.manifest, it))) }
    return draftSummary(draft).put("manifest", manifest).put("assets", JSONArray(draft.assets.keys.sorted())).put("elements", forms)
}

internal fun draftSummary(draft: PlayerDraft): JSONObject = JSONObject().put("draftId", draft.id).put("title", draft.title)
    .put("origin", draft.origin ?: "空白").put("revision", draft.revision).put("updatedAt", draft.updatedAt)
    .put("forms", JSONArray(draftForms(draft.manifest)))
    .put("kind", if (draft.manifest.optString("format") == com.musicone.playerstyle.MSCS_PRESET_FORMAT) "preset" else "player")

internal fun draftPart(draft: PlayerDraft, form: String, element: String?): JSONObject {
    val layout = draftLayout(draft.manifest, form)
    val result = JSONObject().put("draftId", draft.id).put("form", form)
    if (element != null) return result.put("element", findPlace(layout, element).element)
    if (layout.toString().length <= WHOLE_LAYOUT_CHARS) return result.put("layout", layout)
    val page = JSONObject(layout.toString()).apply { remove("elements") }
    return result.put("page", page).put("elements", outline(layout)).put("note", "布局较长，只列目录；传 element 读取单个元素")
}

/** 叠放顺序就是目录顺序，靠后的在上面。 */
private fun outline(owner: JSONObject): JSONArray = JSONArray().also { result ->
    val array = children(owner) ?: return@also
    for (index in 0 until array.length()) {
        val element = array.optJSONObject(index) ?: continue
        val item = JSONObject().put("id", element.optString("id")).put("type", element.optString("type"))
        outline(element).takeIf { it.length() > 0 }?.let { item.put("elements", it) }
        result.put(item)
    }
}

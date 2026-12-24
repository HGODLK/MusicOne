package com.musicone.playerstyle.draft

import com.musicone.playerstyle.MSCS_LAYOUT_FORMS
import org.json.JSONArray
import org.json.JSONObject

/** 元素在布局里的位置：所在数组和下标。 */
internal class DraftPlace(val siblings: JSONArray, val index: Int) { val element: JSONObject get() = siblings.getJSONObject(index) }

/**
 * 依次执行一批修改，返回改好的新清单；任何一条写错都整批不生效，[manifest] 不变。
 * 这里只管把内容放到正确的位置，内容是否合规范由检查负责。
 */
internal fun editDraft(manifest: JSONObject, operations: List<JSONObject>): JSONObject {
    require(operations.isNotEmpty()) { "operations 不能为空" }
    val result = JSONObject(manifest.toString())
    operations.forEachIndexed { index, operation ->
        try { applyOperation(result, operation) }
        catch (error: IllegalArgumentException) { throw IllegalArgumentException("operations[$index]：${error.message}；整批都没有生效", error) }
    }
    return result
}

private val OPERATIONS = listOf("put_element", "update_element", "remove_element", "move_element", "set_layout", "put_form", "copy_form", "remove_form", "set_manifest")
/** 由宿主管理或有专门操作的清单字段。 */
private val FIXED_MANIFEST = setOf("layouts", "format", "schemaVersion")
// 作者由宿主署名，模型不能改。
private val HOST_MANIFEST = setOf("author")

private fun applyOperation(manifest: JSONObject, operation: JSONObject) {
    when (val op = operation.optString("op")) {
        "set_manifest" -> {
            val changes = operation.body("changes")
            FIXED_MANIFEST.firstOrNull(changes::has)?.let { throw IllegalArgumentException("set_manifest 不能改 $it；改布局用 put_form、set_layout 或元素操作") }
            HOST_MANIFEST.firstOrNull(changes::has)?.let { throw IllegalArgumentException("set_manifest 不能改 $it，作者由应用填写") }
            mergePatch(manifest, changes)
        }
        "copy_form" -> {
            val from = draftLayout(manifest, operation.text("from"))
            operation.forms("to").forEach { layouts(manifest).put(it, JSONObject(from.toString())) }
        }
        "put_form" -> operation.forms().forEach { layouts(manifest).put(it, JSONObject(operation.body("layout").toString())) }
        "remove_form" -> operation.forms().forEach { draftLayout(manifest, it); layouts(manifest).remove(it) }
        "set_layout" -> operation.forms().forEach { form ->
            val changes = operation.body("changes")
            require(!changes.has("elements")) { "set_layout 只改背景和整页字段；元素用 put_element、update_element" }
            mergePatch(draftLayout(manifest, form), changes)
        }
        "put_element" -> operation.forms().forEach { form ->
            val layout = draftLayout(manifest, form)
            val element = JSONObject(operation.body("element").toString())
            val id = element.text("id")
            val parent = operation.optString("parent")
            val existing = if (parent.isBlank()) findPlaces(layout, id).singleOrNull() else null
            if (existing != null && !operation.hasPosition()) existing.siblings.put(existing.index, element)
            else {
                existing?.let { it.siblings.remove(it.index) }
                insert(layout, parent, element, operation)
            }
        }
        "update_element" -> operation.forms().forEach { form -> mergePatch(place(manifest, form, operation.text("id")).element, operation.body("changes")) }
        "remove_element" -> operation.forms().forEach { form -> place(manifest, form, operation.text("id")).let { it.siblings.remove(it.index) } }
        "move_element" -> operation.forms().forEach { form ->
            val layout = draftLayout(manifest, form)
            val from = place(manifest, form, operation.text("id"))
            val element = from.element
            // 没写 parent 就在原来那一层里挪。
            val target = if (operation.has("parent")) null else from.siblings
            require(target != null || operation.optString("parent").isBlank() || findPlaces(element, operation.getString("parent")).isEmpty() &&
                element.optString("id") != operation.getString("parent")) { "不能把元素放进它自己里面" }
            from.siblings.remove(from.index)
            insert(layout, operation.optString("parent"), element, operation, target)
        }
        else -> throw IllegalArgumentException("不支持的 op：$op，可用：${OPERATIONS.joinToString("、")}")
    }
}

private fun JSONObject.hasPosition() = has("before") || has("after") || has("index")

private fun insert(layout: JSONObject, parent: String, element: JSONObject, operation: JSONObject, siblings: JSONArray? = null) {
    val target = siblings ?: if (parent.isBlank()) children(layout, create = true)!! else {
        val owner = findPlace(layout, parent).element
        children(owner, create = true) ?: throw IllegalArgumentException("$parent 是 ${owner.optString("type")}，里面不能放元素；parent 只能是 group、stack 或 queueList")
    }
    fun indexOf(id: String) = (0 until target.length()).firstOrNull { target.optJSONObject(it)?.optString("id") == id }
        ?: throw IllegalArgumentException("同一层里没有元素 $id，这一层有：${ids(target)}")
    val index = when {
        operation.has("before") -> indexOf(operation.getString("before"))
        operation.has("after") -> indexOf(operation.getString("after")) + 1
        operation.has("index") -> operation.getInt("index").coerceIn(0, target.length())
        else -> target.length()
    }
    for (position in target.length() downTo index + 1) target.put(position, target.get(position - 1))
    target.put(index, element)
}

/** 子元素数组；队列模板的子元素写在 item 里。不能放子元素的类型返回空。 */
internal fun children(owner: JSONObject, create: Boolean = false): JSONArray? {
    val holder = when (owner.optString("type")) {
        "queueList" -> owner.optJSONObject("item") ?: if (create) JSONObject().also { owner.put("item", it) } else return null
        "", "group", "stack" -> owner
        else -> return null
    }
    return holder.optJSONArray("elements") ?: if (create) JSONArray().also { holder.put("elements", it) } else null
}

internal fun draftLayout(manifest: JSONObject, form: String): JSONObject = manifest.optJSONObject("layouts")?.optJSONObject(form)
    ?: throw IllegalArgumentException("草稿没有 $form 形态，已有：${draftForms(manifest).joinToString("、").ifEmpty { "无" }}；新建用 put_form 或 copy_form")

internal fun draftForms(manifest: JSONObject): List<String> = manifest.optJSONObject("layouts")?.let { all -> MSCS_LAYOUT_FORMS.filter { all.optJSONObject(it) != null } }.orEmpty()

/** 不同分组里可以有同名元素，写“分组/元素”指明是哪一个。 */
internal fun findPlace(layout: JSONObject, path: String): DraftPlace {
    val found = findPlaces(layout, path)
    if (found.size == 1) return found.single()
    if (found.isEmpty()) throw IllegalArgumentException("没有元素 $path，已有：${allIds(layout).joinToString("、")}")
    throw IllegalArgumentException("有 ${found.size} 个元素都叫 $path，用“分组id/元素id”指明")
}

private fun findPlaces(owner: JSONObject, path: String): List<DraftPlace> {
    val array = children(owner) ?: return emptyList()
    val parent = path.substringBefore('/', "")
    val id = path.substringAfter('/')
    return (0 until array.length()).flatMap { index ->
        val element = array.optJSONObject(index) ?: return@flatMap emptyList()
        val own = if (parent.isEmpty() && element.optString("id") == id) listOf(DraftPlace(array, index)) else emptyList()
        own + if (parent.isNotEmpty() && element.optString("id") == parent) findPlaces(element, id) else findPlaces(element, path)
    }
}

private fun place(manifest: JSONObject, form: String, id: String) =
    try { findPlace(draftLayout(manifest, form), id) } catch (error: IllegalArgumentException) { throw IllegalArgumentException("$form ${error.message}", error) }

private fun allIds(owner: JSONObject): List<String> = children(owner)?.let { array ->
    (0 until array.length()).mapNotNull(array::optJSONObject).flatMap { listOf(it.optString("id")) + allIds(it) } }.orEmpty()

private fun ids(array: JSONArray) = (0 until array.length()).joinToString("、") { array.optJSONObject(it)?.optString("id").orEmpty() }

/** 只改写到的字段：对象逐层合并，null 删除，数组整个替换。 */
internal fun mergePatch(target: JSONObject, changes: JSONObject) {
    changes.keys().asSequence().toList().forEach { key ->
        when (val value = changes.get(key)) {
            JSONObject.NULL -> target.remove(key)
            is JSONObject -> {
                val current = target.optJSONObject(key) ?: JSONObject().also { target.put(key, it) }
                mergePatch(current, value)
            }
            is JSONArray -> target.put(key, JSONArray(value.toString()))
            else -> target.put(key, value)
        }
    }
}

private fun layouts(manifest: JSONObject) = manifest.optJSONObject("layouts") ?: JSONObject().also { manifest.put("layouts", it) }

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf(String::isNotBlank) ?: throw IllegalArgumentException("缺少 $key")

/** 有的模型会把对象写成一段 JSON 文本，一样认。 */
private fun JSONObject.body(key: String): JSONObject = when (val raw = opt(key)) {
    is JSONObject -> raw
    is String -> runCatching { JSONObject(raw) }.getOrNull()
    else -> null
} ?: throw IllegalArgumentException("$key 必须是对象")

/** 可以写一个形态，也可以写数组同时改几个。 */
private fun JSONObject.forms(key: String = "form"): List<String> {
    val raw = opt(key)
    val forms = if (raw is JSONArray) (0 until raw.length()).map(raw::optString) else listOfNotNull(raw as? String)
    require(forms.isNotEmpty()) { "缺少 $key，可用：${MSCS_LAYOUT_FORMS.joinToString("、")}" }
    forms.firstOrNull { it !in MSCS_LAYOUT_FORMS }?.let { throw IllegalArgumentException("没有 $it 这种形态，可用：${MSCS_LAYOUT_FORMS.joinToString("、")}") }
    return forms
}

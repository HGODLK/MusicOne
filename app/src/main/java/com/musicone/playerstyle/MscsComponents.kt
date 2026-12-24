package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/** 在校验前把组件实例还原为普通原生元素，保留原始清单供导出和升级使用。 */
internal fun expandMscsLayout(manifest: JSONObject, raw: JSONObject, form: String): JSONObject {
    if (manifest.optString("capability") != "croissant" || manifest.optInt("schemaVersion") != 2) return raw
    if (!manifest.has("components") && !manifest.has("tokens") && !raw.has("variants") && !raw.toString().contains("\"repeat\"")) return raw
    val variant = raw.optJSONObject("variants")?.optJSONObject(form)
    val root = deepCopyMscsJson(raw)
    root.remove("variants")
    variant?.let { deepCopyMscsJson(it) }?.let { overrides -> overrides.keys().forEach { root.put(it, overrides.get(it)) } }
    val components = manifest.optJSONObject("components") ?: JSONObject()
    val tokens = manifest.optJSONObject("tokens") ?: JSONObject()
    val vars = root.optJSONObject("variables") ?: JSONObject()
    val commands = root.optJSONObject("commands") ?: JSONObject()
    var budget = 0
    fun expand(value: Any, params: Map<String, Any>, trail: List<String>, level: Int): Any {
        require(level <= 48 && ++budget <= 65536) { "组件展开过深或过大：$trail" }
        if (value is String) {
            if (value.startsWith("@slot.")) {
                val slot = params[value] ?: throw IllegalArgumentException("组件插槽未填充：$value")
                require(slot is JSONObject || slot is JSONArray) { "插槽需要元素或元素数组" }
                return if (slot is JSONObject) deepCopyMscsJson(slot) else JSONArray(slot.toString())
            }
            if (value.startsWith("@prop.")) return when (val prop = params[value.substringAfter('.')] ?: throw IllegalArgumentException("组件参数不存在：$value")) {
                is JSONObject -> deepCopyMscsJson(prop)
                is JSONArray -> JSONArray(prop.toString())
                else -> prop
            }
            if (value.startsWith("@token.")) return tokens.get(value.substringAfter('.')).also {
                require(it is Number || it is String || it is Boolean) { "主题变量需要标量：$value" }
            }
            return value
        }
        if (value is JSONArray) return JSONArray().apply {
            for (index in 0 until value.length()) {
                val item = value.get(index)
                if (item is JSONObject && item.optString("type") == "repeat") {
                    val data = item.getJSONArray("items")
                    val template = item.getJSONObject("template")
                    require(data.length() <= MSCS_MAX_ELEMENT_COUNT) { "重复条目过多" }
                    val ids = hashSetOf<String>()
                    repeat(data.length()) { i ->
                        val row = data.getJSONObject(i)
                        val key = row.optString("key", i.toString())
                        require(ids.add(key)) { "集合条目标识重复：$key" }
                        val props = row.fields() + mapOf("index" to i, "count" to data.length(), "key" to key)
                        val instance = expand(merged(template, JSONObject().put("id", item.getString("id") + "_" + key)),
                            params + props, trail, level + 1)
                        put(instance)
                    }
                } else put(expand(item, params, trail, level + 1))
            }
        }
        if (value !is JSONObject) return value
        if (value.optString("type") != "component") return JSONObject().apply {
            value.keys().forEach { key -> put(key, expand(value.get(key), params, trail, level + 1)) }
        }
        val name = value.getString("use")
        val id = value.getString("id")
        require(name !in trail && trail.size < 10) { "组件循环或嵌套过深：$trail → $name" }
        val definition = components.optJSONObject(name) ?: throw IllegalArgumentException("组件 $id 引用了未知模板 $name")
        val args = definition.optJSONObject("defaults").fields() + value.optJSONObject("props").fields()
        val slots = definition.optJSONObject("slots").fields() + value.optJSONObject("slots").fields()
        val resolved = (args + slots.mapKeys { "@slot." + it.key }).mapValues { expand(it.value, params, trail, level + 1) }
        val locals = definition.optJSONObject("variables").fields()
        val events = definition.optJSONObject("commands").fields()
        fun local(key: String) = (id + "_" + key).also { require(MscsName.matches(it)) { "组件局部名称无效：$it" } }
        fun scope(v: Any): Any = when (v) {
            is String -> when {
                v.startsWith("@local.") -> "@var." + local(v.substringAfter('.'))
                v.startsWith("local:") -> "run:" + local(v.substringAfter(':'))
                else -> v
            }
            is JSONArray -> JSONArray().apply { repeat(v.length()) { put(scope(v.get(it))) } }
            is JSONObject -> JSONObject().apply { v.keys().forEach { put(it, scope(v.get(it))) } }
            else -> v
        }
        for ((key, initial) in locals) {
            require(!vars.has(local(key))) { "组件变量冲突：$id.$key" }
            vars.put(local(key), expand(initial, resolved, trail, level + 1))
        }
        for ((key, event) in events) {
            require(!commands.has(local(key)) && event is JSONObject) { "组件命令冲突：$id.$key" }
            commands.put(local(key), JSONObject().apply { event.keys().forEach { target ->
                require(target in locals) { "组件未声明局部变量：$target" }
                put(local(target), scope(expand(event.get(target), resolved, trail, level + 1)))
            } })
        }
        val body = scope(definition.getJSONObject("element")) as JSONObject
        val overrides = JSONObject().apply { value.keys().forEach { key ->
            if (key !in setOf("type", "props", "use", "slots")) put(key, value.get(key))
        } }
        return expand(merged(body, overrides), resolved + ("id" to id), trail + name, level + 1)
    }
    root.remove("variables")
    root.remove("commands")
    val result = expand(root, emptyMap(), emptyList(), 0) as JSONObject
    if (vars.length() > 0) result.put("variables", vars)
    if (commands.length() > 0) result.put("commands", commands)
    return result
}

private fun JSONObject?.fields(): Map<String, Any> = this?.let { obj ->
    obj.keys().asSequence().associateWith { obj.get(it) }
}.orEmpty()

private fun merged(base: JSONObject, overrides: JSONObject): JSONObject = JSONObject().apply {
    base.keys().forEach { put(it, base.get(it)) }
    overrides.keys().forEach { key ->
        val old = base.optJSONObject(key)
        val next = overrides.optJSONObject(key)
        put(key, if (old != null && next != null) merged(old, next) else overrides.get(key))
    }
}

package com.musicone.playerstyle

import org.json.JSONArray
import org.json.JSONObject

/** 校验并规范化 settings 数组，返回可用设置键表供元素 visibleWhen 引用检查。 */
internal fun validateMscsSettings(manifest: JSONObject, assets: Map<String, ByteArray> = emptyMap()): Map<String, JSONObject> {
    if (!hasMscsValue(manifest, "settings")) return emptyMap()
    val raw = manifest.get("settings")
    require(raw is JSONArray) { "settings 必须是数组" }
    require(raw.length() <= MSCS_MAX_SETTING_COUNT) { "settings 数量超过上限 ${MSCS_MAX_SETTING_COUNT}" }
    val result = LinkedHashMap<String, JSONObject>()
    for (index in 0 until raw.length()) {
        val item = raw.opt(index)
        mscsGuard {
            require(item is JSONObject) { "settings[$index] 必须是对象" }
            val label = "settings[$index]"
            val key = requireMscsString(item, "key", label)
            require(MSCS_SAFE_ID.matches(key)) { "$label.key 含非法字符或长度超出限制" }
            val display = requireMscsString(item, "label", label)
            require(display.isNotBlank()) { "$label.label 不能为空" }
            val type = requireMscsString(item, "type", label)
            require(type in MSCS_SETTING_TYPES || type in MSCS_EXTENDED_SETTINGS) { "$label.type 不支持：$type，可用：${(MSCS_SETTING_TYPES + MSCS_EXTENDED_SETTINGS).joinToString("、")}" }
            when (type) {
                in MSCS_EXTENDED_SETTINGS -> normalizeMscsExtendedSetting(item, type, label, assets)
                "switch" -> normalizeSwitchSetting(item, label)
                "slider" -> normalizeSliderSetting(item, label)
                "choice" -> normalizeChoiceSetting(item, label)
            }
            require(!result.containsKey(key)) { "设置键重复：$key" }
            result[key] = item
        }
        // 设置项本身写错时仍记住这个键，引用它的元素不跟着报“未定义”。
        (item as? JSONObject)?.optString("key")?.takeIf(String::isNotEmpty)?.let { if (it !in result) result[it] = item }
    }
    return result
}

/** 校验 layouts 对象；内联布局会被就地迁移/裁剪，路径布局加载后单独校验。 */
internal fun validateMscsLayouts(
    manifest: JSONObject,
    settings: Map<String, JSONObject>,
    assets: Map<String, ByteArray>,
) {
    require(hasMscsValue(manifest, "layouts")) { "清单缺少 layouts" }
    val raw = manifest.get("layouts")
    require(raw is JSONObject) { "layouts 必须是对象" }
    val forms = mutableListOf<String>()
    val iterator = raw.keys()
    while (iterator.hasNext()) forms.add(iterator.next())
    var recognized = 0
    for (form in forms) {
        // 未知形态键视为二期预留：不解析、不加载、不执行，避免旧宿主误用新语义。
        if (form !in MSCS_LAYOUT_FORMS) continue
        recognized++
        val value = raw.opt(form)
        // 每个布局各算各的元素数量。
        val scope = mscsExtendedScope(manifest, settings, assets)
        mscsGuard { when {
            value is JSONObject -> validateMscsLayout(expandMscsLayout(manifest, value, form), "布局 $form", settings, assets, scope)
            value is String -> {
                val path = validateMscsLayoutPath(value)
                val bytes = assets[path] ?: throw IllegalArgumentException("布局文件不存在：$path")
                val parsed = parseMscsJsonObject(bytes, "布局文件 $path")
                validateMscsLayout(expandMscsLayout(manifest, parsed, form), "布局文件 $path", settings, assets, scope)
            }
            else -> throw IllegalArgumentException("布局 $form 必须是对象或包内 layouts/xxx.json 路径")
        } }
    }
    require(recognized > 0) { "layouts 至少需要声明一种受支持的布局形态" }
}

/** 校验单个布局：背景、元素数组、元素引用关系与可见性设置引用。 */
internal fun validateMscsLayout(
    layout: JSONObject,
    label: String,
    settings: Map<String, JSONObject>,
    assets: Map<String, ByteArray>,
    scope: MscsExtendedScope,
) {
    if (scope.defaultOnly) requireDefaultLayout(layout, label)
    val backgrounds = mscsGuard(emptyList()) {
        if (hasMscsValue(layout, "background")) mscsBackgroundLayers(layout, label) else emptyList() }
    backgrounds.forEachIndexed { index, background ->
        val name = if (backgrounds.size == 1) "$label.background" else "$label.background[$index]"
        mscsGuard { normalizeMscsBackground(background, name, settings, assets, scope) }
    }
    if (hasMscsValue(layout, "contentColor")) validateMscsColorField(layout, "contentColor", label, settings)
    if (hasMscsValue(layout, "baseColor")) validateMscsColorField(layout, "baseColor", label, settings)
    validateMscsFlag(layout, "automixColor", label, settings)
    validateMscsFlag(layout, "retainOnClose", label, settings)
    layout.optJSONObject("systemBars")?.let { bars ->
        for (bar in listOf("status", "navigation")) {
            require(!bars.has(bar) || bars.optString(bar) in setOf("light", "dark", "auto", "inherit")) {
                "$label.systemBars.$bar 图标明暗设置无效"
            }
        }
    }
    validateMscsControls(layout)
    if (layout.has("timelines")) validateMscsPlayheads(layout, scope)
    validateMscsIdleActions(layout, label, settings)
    validateMscsDrag(layout, label, scope)
    require(hasMscsValue(layout, "elements")) { "$label 缺少 elements" }
    val elements = layout.get("elements")
    require(elements is JSONArray) { "$label.elements 必须是数组" }
    // 要求非空：空布局会让自定义播放页只剩背景，用户无法操作，等同于手势锁死。
    require(elements.length() in 1..MSCS_MAX_ELEMENT_COUNT) {
        "$label.elements 数量必须在 1..$MSCS_MAX_ELEMENT_COUNT"
    }
    require((0 until elements.length()).count { elements.optJSONObject(it)?.optString("type") == "viewport" } <= 1) {
        "$label 只能有一个菜单视口"
    }
    val ids = HashSet<String>()
    val shared = HashSet<String>()
    var blurLayers = backgrounds.count { it.usesBlurLayer() }
    for (index in 0 until elements.length()) {
        val element = elements.opt(index)
        mscsGuard {
            require(element is JSONObject) { "$label.elements[$index] 必须是对象" }
            normalizeMscsElement(element, "$label.elements[$index]", settings, scope)
            blurLayers += element.blurLayers()
            mscsGuard { require(blurLayers <= 3) { "$label 同时声明的模糊图层不能超过 3 层" } }
            // stack 里的元素与外面同在一层，id 也不能重复。
            for ((item, _) in mscsFlattenStacks(JSONArray().put(element))) {
                if (item.has("sharedId")) require(shared.add(item.getString("sharedId"))) { "$label 的 sharedId 重复" }
                val id = item.getString("id")
                mscsGuard { require(ids.add(id)) { "$label 元素 id 重复：$id" } }
            }
        }
    }
    mscsGuard { checkMscsStacks(elements, label, grouped = false) }
    mscsGuard { checkMscsRelations(elements, ids, label, screen = true) }
}

/** 可以是单层对象，也可以写成数组由下往上叠。 */
private fun mscsBackgroundLayers(layout: JSONObject, label: String): List<JSONObject> {
    val raw = layout.get("background")
    if (raw !is JSONArray) {
        require(raw is JSONObject) { "$label.background 必须是对象" }
        return listOf(raw)
    }
    require(raw.length() in 1..MSCS_MAX_BACKGROUND_LAYERS) { "$label.background 必须是 1～$MSCS_MAX_BACKGROUND_LAYERS 层" }
    return (0 until raw.length()).map { index ->
        requireNotNull(raw.optJSONObject(index)) { "$label.background[$index] 必须是对象" }
    }
}

/** relativeTo 只能指向同一层里的元素，且不能互相挂成一圈。 */
internal fun checkMscsRelations(elements: JSONArray, ids: Set<String>, label: String, screen: Boolean = false) {
    val parents = HashMap<String, String>()
    for ((element, stack) in mscsFlattenStacks(elements)) {
        // 元素的位置由所在 stack 决定，stack 再挂回自己里面的元素就收不住了。
        if (stack != null) parents[element.getString("id")] = stack
        else if (hasMscsValue(element, "relativeTo")) {
            val child = element.getString("id")
            val parent = element.getString("relativeTo")
            // 整块屏幕和挖孔只给最外层参照，分组里的坐标以分组自己的框为准。
            if (screen && parent in MSCS_SCREEN_REFERENCES) continue
            mscsGuard {
                require(ids.contains(parent)) { "$label 元素 $child 的 relativeTo 指向不存在的元素 $parent" }
                parents[child] = parent
            }
        }
    }
    // 逐条链路检查循环挂接；循环会让布局/手势挂接递归无法收敛，直接拒绝保证不会锁死。
    for (id in ids) {
        val seen = HashSet<String>()
        var current: String? = id
        while (current != null) {
            require(seen.add(current)) { "$label 元素 relativeTo 存在循环挂接：$id" }
            current = parents[current]
        }
    }
}

private fun normalizeSwitchSetting(item: JSONObject, label: String) {
    if (hasMscsValue(item, "default")) {
        require(item.get("default") is Boolean) { "$label.default 必须是布尔值" }
    } else {
        item.put("default", false)
    }
    validateOptionalStringArray(item, "options", label)
}

private fun normalizeSliderSetting(item: JSONObject, label: String) {
    val rawMin = optionalMscsNumber(item, "min", label) ?: 0.0
    val rawMax = optionalMscsNumber(item, "max", label) ?: 1.0
    val min = rawMin.coerceIn(-MSCS_MAX_SETTING_VALUE, MSCS_MAX_SETTING_VALUE)
    val max = rawMax.coerceIn(-MSCS_MAX_SETTING_VALUE, MSCS_MAX_SETTING_VALUE)
    require(min <= max) { "$label 的 min 不能大于 max" }
    item.put("min", min)
    item.put("max", max)
    mscsClamped(label, "min", rawMin, min)
    mscsClamped(label, "max", rawMax, max)
    val default = optionalMscsNumber(item, "default", label)
    default?.let { mscsClamped(label, "default", it, it.coerceIn(min, max)) }
    item.put("default", (default ?: 0.0).coerceIn(min, max))
    validateOptionalStringArray(item, "options", label)
}

private fun normalizeChoiceSetting(item: JSONObject, label: String) {
    require(hasMscsValue(item, "options")) { "$label 缺少 options" }
    val rawOptions = item.get("options")
    require(rawOptions is JSONArray) { "$label.options 必须是字符串数组" }
    require(rawOptions.length() in 1..MSCS_MAX_SETTING_OPTIONS) {
        "$label.options 数量必须在 1..${MSCS_MAX_SETTING_OPTIONS}"
    }
    val options = ArrayList<String>()
    for (index in 0 until rawOptions.length()) {
        val option = rawOptions.opt(index)
        require(option is String && option.isNotBlank()) { "$label.options[$index] 必须是非空字符串" }
        require(options.add(option)) { "$label.options 存在重复项：$option" }
    }
    if (hasMscsValue(item, "default")) {
        val default = item.get("default")
        require(default is String && default in options) { "$label.default 必须是 options 之一" }
    } else {
        item.put("default", options.first())
    }
}

private fun validateOptionalStringArray(item: JSONObject, key: String, label: String) {
    if (!hasMscsValue(item, key)) return
    val value = item.get(key)
    require(value is JSONArray) { "$label.$key 必须是字符串数组" }
    for (index in 0 until value.length()) {
        val entry = value.opt(index)
        require(entry is String && entry.isNotBlank()) { "$label.$key[$index] 必须是非空字符串" }
    }
}

private fun normalizeMscsBackground(
    background: JSONObject,
    label: String,
    settings: Map<String, JSONObject>,
    assets: Map<String, ByteArray>,
    scope: MscsExtendedScope,
) {
    val type = if (hasMscsValue(background, "type")) {
        val declared = requireMscsString(background, "type", label)
        require(declared in MSCS_BACKGROUND_TYPES || declared in MSCS_EXTENDED_BACKGROUNDS) {
            "$label.type 不支持：$declared，可用：${(MSCS_BACKGROUND_TYPES + MSCS_EXTENDED_BACKGROUNDS).joinToString("、")}" }
        declared
    } else {
        "solid".also { background.put("type", it) }
    }
    for (key in listOf("color", "endColor")) {
        if (hasMscsValue(background, key)) {
            validateMscsColorField(background, key, label, settings)
        }
    }
    mscsGuard { when (type) {
        "solid" -> require(hasMscsValue(background, "color")) { "$label 缺少 color" }
        "gradient" -> if (!hasMscsValue(background, "colors")) {
            require(hasMscsValue(background, "color")) { "$label 缺少 color" }
            require(hasMscsValue(background, "endColor")) { "$label 缺少 endColor" }
        }
        "video" -> scope.video(requireMscsString(background, "asset", label), "$label.asset")
        "image" -> scope.image(requireMscsString(background, "asset", label), "$label.asset")
        "flow" -> validateMscsFlowAsset(background, label, assets)
    } }
    // 模糊半径统一裁剪到上限，避免超大模糊导致 GPU 过载、界面卡死。
    clampMscsBlur(background, label, settings)
    clampMscsLayoutNumber(background, "opacity", 0.0, 1.0, label, null, settings)
    validateMscsExtendedBackground(background, label, scope)
}

private fun validateMscsFlowAsset(background: JSONObject, label: String, assets: Map<String, ByteArray>) {
    if (!hasMscsValue(background, "asset")) return
    val asset = requireMscsString(background, "asset", label)
    validateMscsAssetPath(asset, "$label.asset")
    val bytes = assets[asset] ?: throw IllegalArgumentException("$label 引用的图片不存在：$asset")
    validateMscsImage(bytes, "$label 图片 $asset")
}

// 设置绑定可能在播放中开启模糊，计入布局预算。
private fun JSONObject.usesBlurLayer() = listOf("blur", "blurRadius", "blurDp").any {
    hasMscsValue(this, it) && (opt(it) is String || optDouble(it, 0.0) > 0.0)
}

/** 元素自身、状态覆盖和分组里的子元素一起算；同一元素的多个状态只占一层。 */
private fun JSONObject.blurLayers(): Int {
    val states = optJSONObject("states")
    val own = usesBlurLayer() || states?.keys()?.asSequence()?.any { states.optJSONObject(it)?.usesBlurLayer() == true } == true
    val children = optJSONArray("elements") ?: optJSONObject("item")?.optJSONArray("elements")
    return (if (own) 1 else 0) + (0 until (children?.length() ?: 0)).sumOf { children?.optJSONObject(it)?.blurLayers() ?: 0 }
}

internal fun normalizeMscsElement(element: JSONObject, label: String, settings: Map<String, JSONObject>,
    scope: MscsExtendedScope) {
    mscsGuard { require(MSCS_SAFE_ID.matches(requireMscsString(element, "id", label))) { "$label.id 含非法字符或长度超出限制" } }
    mscsGuard {
        val type = requireMscsString(element, "type", label)
        require(type in MSCS_ELEMENT_TYPES || type in MSCS_EXTENDED_TYPES) {
            "$label.type 不支持：$type，可用：${(MSCS_ELEMENT_TYPES + MSCS_EXTENDED_TYPES).joinToString("、")}" }
    }
    if (hasMscsValue(element, "relativeTo")) {
        val target = mscsGuard("") { requireMscsString(element, "relativeTo", label) }
        mscsGuard { require(MSCS_SAFE_ID.matches(target) || target in MSCS_SCREEN_REFERENCES) { "$label.relativeTo 含非法字符或长度超出限制" } }
    }
    normalizeMscsGeometry(element, label, settings, defaults = true)
    validateMscsVisibility(element, label, settings, scope)
    validateMscsExtendedElement(element, label, scope)
}

/** 位置、尺寸、模糊、透明度与 style；状态覆盖复用同一套规则，只是不补默认值。 */
internal fun normalizeMscsGeometry(element: JSONObject, label: String, settings: Map<String, JSONObject>, defaults: Boolean) {
    if (hasMscsValue(element, "anchor")) mscsGuard {
        val anchor = requireMscsString(element, "anchor", label)
        require(anchor in MSCS_ELEMENT_ANCHORS) { "$label.anchor 不支持：$anchor，可用：${MSCS_ELEMENT_ANCHORS.joinToString("、")}" }
    } else if (defaults) {
        element.put("anchor", "center")
    }
    val origin = if (defaults) 0.0 else null
    // 比例坐标放宽至 -1..2，允许元素在屏外待命滑入或做封面出血构图。
    clampMscsLayoutNumber(element, "x", MSCS_MIN_POSITION, MSCS_MAX_POSITION, label, origin, settings)
    clampMscsLayoutNumber(element, "y", MSCS_MIN_POSITION, MSCS_MAX_POSITION, label, origin, settings)
    clampMscsLayoutNumber(element, "dx", -MSCS_MAX_OFFSET_DP, MSCS_MAX_OFFSET_DP, label, origin, settings)
    clampMscsLayoutNumber(element, "dy", -MSCS_MAX_OFFSET_DP, MSCS_MAX_OFFSET_DP, label, origin, settings)
    clampMscsLayoutNumber(element, "width", 0.0, 1.0, label, null, settings)
    clampMscsLayoutNumber(element, "height", 0.0, 1.0, label, null, settings)
    clampMscsLayoutNumber(element, "widthDp", 0.0, MSCS_MAX_SIZE_DP, label, null, settings)
    clampMscsLayoutNumber(element, "heightDp", 0.0, MSCS_MAX_SIZE_DP, label, null, settings)
    clampMscsBlur(element, label, settings)
    clampMscsLayoutNumber(element, "opacity", 0.0, 1.0, label, null, settings)
    if (hasMscsValue(element, "style")) mscsGuard {
        val style = element.get("style")
        require(style is JSONObject) { "$label.style 必须是对象" }
        normalizeMscsStyle(style, "$label.style", settings)
    }
}

/** 模糊相关字段统一裁剪到 [0, MSCS_MAX_BLUR_DP]，兼容 blur/blurRadius/blurDp 三种常见写法。 */
private fun clampMscsBlur(obj: JSONObject, label: String, settings: Map<String, JSONObject>) {
    for (key in listOf("blur", "blurRadius", "blurDp")) {
        clampMscsLayoutNumber(obj, key, 0.0, MSCS_MAX_BLUR_DP, label, null, settings)
    }
}

/**
 * 布局数值字段：缺省可补默认值；数字裁剪到区间，字符串数字按数值裁剪；
 * `$key` / `${key}` 绑定保留原样交给渲染层按设置值解析，但要求绑定键已在 settings 中声明。
 */
internal fun clampMscsLayoutNumber(
    obj: JSONObject,
    key: String,
    min: Double,
    max: Double,
    label: String,
    defaultValue: Double?,
    settings: Map<String, JSONObject>,
) {
    if (!hasMscsValue(obj, key)) {
        if (defaultValue != null) obj.put(key, defaultValue)
        return
    }
    mscsGuard { when (val raw = obj.get(key)) {
        is Number -> {
            val value = raw.toDouble()
            require(value.isFinite()) { "$label.$key 必须是有限数字" }
            obj.put(key, value.coerceIn(min, max))
            mscsClamped(label, key, value, value.coerceIn(min, max))
        }
        is Boolean -> {
            // 与渲染层保持一致：布尔值按 1/0 参与数值计算。
            obj.put(key, (if (raw) 1.0 else 0.0).coerceIn(min, max))
        }
        is String -> {
            val bindingKey = parseMscsSettingBinding(raw)
            if (bindingKey != null) {
                require(MSCS_SAFE_ID.matches(bindingKey)) { "$label.$key 绑定键无效：$raw" }
                require(settings.containsKey(bindingKey)) {
                    "$label.$key 引用了未定义的设置键：$bindingKey"
                }
                obj.put(key, raw)
            } else {
                val number = raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                require(number != null) { "$label.$key 必须是数字、数字字符串或设置绑定" }
                obj.put(key, number.coerceIn(min, max))
                mscsClamped(label, key, number, number.coerceIn(min, max))
            }
        }
        else -> throw IllegalArgumentException("$label.$key 必须是数字、数字字符串或设置绑定")
    } }
}

/** 颜色字段：支持颜色字符串、数字 ARGB 以及 `$key` / `${key}` 设置绑定。 */
internal fun validateMscsColorField(
    obj: JSONObject,
    key: String,
    label: String,
    settings: Map<String, JSONObject>,
) {
    mscsGuard { when (val raw = obj.get(key)) {
        is Number -> {
            val value = raw.toDouble()
            require(value.isFinite() && value >= 0.0 && value <= 0xFFFF_FFFFL.toDouble()) {
                "$label.$key 颜色数值超出范围"
            }
        }
        is String -> {
            val bindingKey = parseMscsSettingBinding(raw)
            if (bindingKey != null) {
                require(MSCS_SAFE_ID.matches(bindingKey)) { "$label.$key 绑定键无效：$raw" }
                require(settings.containsKey(bindingKey)) {
                    "$label.$key 引用了未定义的设置键：$bindingKey"
                }
            } else {
                if (!checkMscsColorReference(raw, settings.keys, "$label.$key")) validateMscsColor(raw, "$label.$key")
            }
        }
        else -> throw IllegalArgumentException("$label.$key 必须是颜色字符串、数字或设置绑定")
    } }
}

private fun optionalMscsNumber(obj: JSONObject, key: String, label: String): Double? {
    if (!hasMscsValue(obj, key)) return null
    val raw = obj.get(key)
    require(raw is Number) { "$label.$key 必须是数字" }
    val value = raw.toDouble()
    require(value.isFinite()) { "$label.$key 必须是有限数字" }
    return value
}

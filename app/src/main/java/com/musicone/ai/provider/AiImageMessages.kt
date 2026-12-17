package com.musicone

import org.json.JSONArray
import org.json.JSONObject

/** 一张图片默认估算占用的 token；首轮请求后会按接口返回的真实用量自动校准。 */
internal const val AI_IMAGE_TOKENS = 1_200

/**
 * 把上下文里的图片编号换成协议格式，直接改写 [messages]。[image] 按编号给出 data URL，未开启视觉能力时传空。
 * 历史和存盘始终只有编号；上下文里的图片每次请求原样带上，保持前缀稳定便于命中缓存。
 */
internal fun attachAiImages(messages: JSONArray, image: ((String) -> String?)?) {
    for (index in 0 until messages.length()) {
        val message = messages.optJSONObject(index) ?: continue
        val refs = message.remove(AI_IMAGE_REFS) as? JSONArray ?: continue
        val ids = (0 until refs.length()).mapNotNull { refs.optString(it).takeIf(String::isNotBlank) }
        if (ids.isEmpty()) continue
        val urls = ArrayList<String>(ids.size)
        val attachedIds = ArrayList<String>(ids.size)
        if (image != null) {
            for (id in ids) image(id)?.let { urls += it; attachedIds += id }
        }
        val missing = ids.size - urls.size
        val base = message.optString("content")
        val idNote = if (message.optString("role") == "user" && attachedIds.isNotEmpty()) {
            "（用户图片编号：${attachedIds.joinToString("、")}）"
        } else ""
        val missingNote = when {
            missing == 0 -> ""
            image == null -> "（当前未开启视觉能力，没有收到图片，不能说看过。）"
            else -> "（其中 $missing 张图片已不可用，未能随本次请求附上。）"
        }
        val text = listOf(base, idNote, missingNote).filter { it.isNotBlank() }.joinToString("\n")
        if (urls.isEmpty()) message.put("content", text)
        else message.put("content", JSONArray().apply {
            if (text.isNotEmpty()) put(JSONObject().put("type", "text").put("text", text))
            urls.forEach { put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", it))) }
        })
    }
}

/** 统计当前上下文里实际附带的图片总张数。 */
internal fun aiImageCount(messages: JSONArray): Int =
    (0 until messages.length()).sumOf { messages.optJSONObject(it)?.optJSONArray(AI_IMAGE_REFS)?.length() ?: 0 }

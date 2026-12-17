package com.musicone

import org.json.JSONObject

/** 只有用户真正发过消息（文字或图片）才保存会话，恢复提示和系统回执不算。 */
internal fun aiFirstUserQuestion(messages: List<AiChatMessageUi>, history: List<JSONObject>): String? =
    messages.firstOrNull { it.role == "user" && (it.text.isNotBlank() || it.images.isNotEmpty()) }
        ?.let { it.text.ifBlank { "[图片]" } }
        ?: history.firstOrNull { it.isAiUserSend() }?.let { it.optString("content").ifBlank { "[图片]" } }

internal fun aiLastUserSentAt(messages: List<AiChatMessageUi>, history: List<JSONObject>): Long = maxOf(
    messages.filter { it.role == "user" }.maxOfOrNull { it.sentAt } ?: 0L,
    history.filter { it.isAiUserSend() }.maxOfOrNull { it.optLong("musiconeSentAt") } ?: 0L,
)

private fun JSONObject.isAiUserSend(): Boolean {
    if (optString("role") != "user") return false
    val hasImages = (optJSONArray(AI_IMAGE_REFS)?.length() ?: 0) > 0
    val text = optString("content")
    if (text.isBlank() && !hasImages) return false
    return has("musiconeTurnId") || hasImages || !listOf(
        "MusicOne从任务断点恢复", "对话从断点恢复", "原生操作",
        "MusicOne原生确认结果", "MusicOne保存的音乐偏好资料", "MusicOne自动压缩的会话记忆",
    ).any(text::startsWith)
}

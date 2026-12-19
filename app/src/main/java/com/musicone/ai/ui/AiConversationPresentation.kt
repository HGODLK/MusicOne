package com.musicone

/** 旧版历史未记录轮次标识，同一用户轮内的连续助手输出合为一条。 */
internal fun aiVisibleMessages(messages: List<AiChatMessageUi>): List<AiChatMessageUi> {
    val visible = mutableListOf<AiChatMessageUi>()
    messages.forEach { message ->
        if (message.text.isBlank() && message.reasoning.isBlank() && !message.isThinking &&
            message.tracks.isEmpty() && message.playlist == null && message.receipt == null &&
            message.images.isEmpty() && message.draftCard == null && message.blocks.isEmpty() &&
            message.result.isNullOrBlank() && message.progressSteps.isEmpty()) return@forEach
        val previous = visible.lastOrNull()
        if (message.role == "assistant" && message.turnId.isBlank() && !message.isNativeReceipt &&
            previous?.role == "assistant" && previous.turnId.isBlank() && !previous.isNativeReceipt) {
            visible[visible.lastIndex] = previous.copy(
                text = listOf(previous.text, message.text).filter(String::isNotBlank).joinToString("\n\n"),
                reasoning = listOf(previous.reasoning, message.reasoning).filter(String::isNotBlank).joinToString("\n\n"),
                tracks = (previous.tracks + message.tracks).distinctBy { it.source to it.id },
                citations = (previous.citations + message.citations).distinct(),
                progressSteps = previous.progressSteps + message.progressSteps,
                result = listOfNotNull(previous.result, message.result).filter(String::isNotBlank).distinct()
                    .joinToString("\n\n").takeIf(String::isNotBlank),
                usage = message.usage ?: previous.usage,
                reasoningElapsedMs = listOfNotNull(previous.reasoningElapsedMs, message.reasoningElapsedMs)
                    .takeIf { it.isNotEmpty() }?.sum(),
                isThinking = previous.isThinking || message.isThinking,
                playlist = message.playlist ?: previous.playlist,
                receipt = message.receipt ?: previous.receipt,
                images = (previous.images + message.images).distinct(),
                draftCard = message.draftCard ?: previous.draftCard,
            )
        } else visible += message
    }
    return visible
}

/** 前面没变的消息直接按引用复用，流式输出时只重算末尾变了的那几条。 */
internal class AiVisibleMessagesCache {
    private var source: List<AiChatMessageUi> = emptyList()
    private var visible: List<AiChatMessageUi> = emptyList()
    private var prefixSizes = emptyList<Int>()

    fun update(messages: List<AiChatMessageUi>): List<AiChatMessageUi> {
        if (messages === source) return visible
        var common = 0
        while (common < source.size && common < messages.size && source[common] === messages[common]) common++
        // 旧格式可能跨消息合并；回退到最后一个未合并边界后仅重算尾部。
        while (common > 0 && common < source.size &&
            source[common].role == "assistant" && source[common].turnId.isBlank() &&
            source[common - 1].role == "assistant" && source[common - 1].turnId.isBlank()) common--
        val result = visible.take(if (common == 0) 0 else prefixSizes[common - 1]).toMutableList()
        val sizes = prefixSizes.take(common).toMutableList()
        for (index in common until messages.size) {
            val tail = aiVisibleMessages(listOfNotNull(result.lastOrNull(), messages[index]))
            if (result.isNotEmpty()) result.removeAt(result.lastIndex)
            result.addAll(tail)
            sizes += result.size
        }
        source = messages
        visible = result
        prefixSizes = sizes
        return visible
    }
}

/** 只有首次预热、历史前插需要等待。发送与流式增量必须使用同一帧的消息和运行状态。 */
internal fun mioVisibleFrame(projected: List<AiChatMessageUi>, prepared: List<AiChatMessageUi>,
    ready: Boolean, flying: Boolean): List<AiChatMessageUi> = when {
    flying -> emptyList()
    !ready -> prepared
    prepared.isNotEmpty() && projected.firstOrNull()?.id != prepared.first().id &&
        projected.any { it.id == prepared.first().id } -> prepared
    else -> projected
}

/** 待回复行与首段正文共用模型轮次 ID，只参与显示，不进入历史、书签或模型上下文。 */
internal fun mioReplyRows(messages: List<AiChatMessageUi>, turn: String?, active: String?): List<AiChatMessageUi> =
    if (turn == null || active != null || messages.any { it.id == turn }) messages
    else messages + AiChatMessageUi(turn, "assistant", "")

/** 预热时不展示空会话，飞行期间即使回复已抵达也保留欢迎项。 */
internal fun mioWelcomeVisible(ready: Boolean, flying: Boolean, empty: Boolean, running: Boolean) =
    ready && (flying || (empty && !running))

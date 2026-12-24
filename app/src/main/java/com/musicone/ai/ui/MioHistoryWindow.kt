package com.musicone

import androidx.compose.runtime.*

/** 控制器会跨页面保留已加载的消息。再次进入时只投影最近一页，不修改模型上下文和持久化数据。 */
internal fun mioHistoryStart(messages: List<AiChatMessageUi>, bookmark: MioBookmark?): Int {
    val recent = (messages.size - MIO_RECENT_PAGE).coerceAtLeast(0)
    if (bookmark == null) return recent
    val anchor = messages.indexOfFirst { it.id == bookmark.id }
    return if (anchor < 0) 0 else minOf(recent, (anchor - MIO_EARLIER_PAGE).coerceAtLeast(0))
}

@Composable
internal fun rememberMioHistoryWindow(source: AiAssistantUiState, reading: MioReadingPosition,
    onAction: (AiUiAction) -> Unit): Pair<AiAssistantUiState, () -> Unit> {
    var start by remember(reading) { mutableIntStateOf(mioHistoryStart(source.messages, reading.target)) }
    val offset = start.coerceAtMost((source.messages.size - MIO_RECENT_PAGE).coerceAtLeast(0))
    val rows = remember(source.messages, offset) { source.messages.subList(offset, source.messages.size) }
    val window = if (offset == 0) source else source.copy(messages = rows, hasEarlierMessages = true)
    return window to {
        if (offset > 0) start = (offset - MIO_EARLIER_PAGE).coerceAtLeast(0)
        else if (source.hasEarlierMessages && !source.loadingEarlierMessages) onAction(AiUiAction.LoadEarlierMessages)
    }
}

/** 首次测量从消息后面的操作栏向上填满视口，最后一条回复即使超过一屏也能直接对齐底部。 */
internal fun mioChatTailIndex(state: AiAssistantUiState, messages: List<AiChatMessageUi>): Int {
    if (messages.isEmpty()) return 0
    val active = mioActiveAssistant(state, messages)
    val rows = mioReplyRows(messages, state.generatingTurnId.takeIf { state.running }, active)
    val earlier = if (state.hasEarlierMessages || state.loadingEarlierMessages) 1 else 0
    val pending = if (state.running && state.generatingTurnId == null && active == null) 1 else 0
    return earlier + rows.size + pending + if (state.error != null) 1 else 0
}

internal fun mioActiveAssistant(state: AiAssistantUiState, messages: List<AiChatMessageUi>): String? =
    if (state.generatingTurnId != null) {
        messages.lastOrNull { it.role == "assistant" && it.turnId == state.generatingTurnId && !it.isNativeReceipt }?.id
    } else messages.lastOrNull()?.takeIf { it.role == "assistant" }?.id

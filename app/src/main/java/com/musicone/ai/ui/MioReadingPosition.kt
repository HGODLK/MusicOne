package com.musicone

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.flow.collect

/** 只记本次运行中各会话的阅读锚点，不缓存消息内容或改动协议历史。 */
internal data class MioBookmark(val id: String, val offset: Int, val depth: Int)
private val bookmarks = linkedMapOf<String, MioBookmark>()

internal class MioReadingPosition(val conversation: String) {
    var target by mutableStateOf(bookmarks[conversation])
        private set
    val intent = AiChatFollowIntent().also { if (target != null) it.readEarlier() }
    private var requested: String? = null

    fun needPage(state: AiAssistantUiState, load: () -> Unit): Boolean {
        val mark = target ?: return false
        if (state.messages.any { it.id == mark.id }) return false
        if (state.loadingEarlierMessages) return true
        if (state.error != null) return false
        val first = state.messages.firstOrNull()?.id
        if (first != null && first != requested && state.hasEarlierMessages && state.messages.size < mark.depth) {
            requested = first
            load()
            return true
        }
        return false
    }

    fun restore(list: LazyListState, index: Int, header: Boolean) {
        val mark = target ?: return
        if (index >= 0) list.requestScrollToItem(index + (if (header) 1 else 0), mark.offset)
        else intent.resumeFollow()
        target = null
    }
}

@Composable
internal fun RememberMioBookmark(reading: MioReadingPosition, list: LazyListState, messages: List<AiChatMessageUi>,
    depth: Int, ready: Boolean) {
    if (!ready || reading.target != null || messages.isEmpty()) return
    val current by rememberUpdatedState(messages)
    val loaded by rememberUpdatedState(depth)
    LaunchedEffect(list, reading) {
        snapshotFlow {
            val index = list.firstVisibleItemIndex
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index >= index && it.key != "earlier-messages" }
            val id = first?.key as? String
            when {
                reading.intent.following -> null
                first != null && id != null && (current.getOrNull(first.index)?.id == id || current.getOrNull(first.index - 1)?.id == id) ->
                    MioBookmark(id, (-first.offset).coerceAtLeast(0), loaded)
                else -> bookmarks[reading.conversation]
            }
        }.collect { mark ->
            bookmarks.remove(reading.conversation)
            if (mark != null) bookmarks[reading.conversation] = mark
            if (bookmarks.size > 64) bookmarks.remove(bookmarks.keys.first())
        }
    }
}

/** 同一条回复内，屏幕上方的过程收起时补偿高度差，避免下方正文跟着跳。 */
internal class MioStageViewport(val list: LazyListState, val intent: AiChatFollowIntent, val top: () -> Float)
internal val LocalMioViewport = staticCompositionLocalOf<MioStageViewport?> { null }

@Composable
internal fun rememberMioStageAnchor(): Modifier {
    val viewport = LocalMioViewport.current ?: return Modifier
    return remember(viewport) {
        var previousHeight = 0
        var above = false
        Modifier.onGloballyPositioned { coords ->
            val height = coords.size.height
            val delta = height - previousHeight
            if (above && delta < 0 && !viewport.intent.following && !viewport.list.isScrollInProgress) {
                viewport.list.dispatchRawDelta(delta.toFloat())
            }
            previousHeight = height
            above = coords.positionInRoot().y + height <= viewport.top()
        }
    }
}

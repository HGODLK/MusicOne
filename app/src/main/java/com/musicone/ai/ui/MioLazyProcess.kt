package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 连续调用共享一个工具组，穿插的思考保留原始位置。 */
internal fun mioProcessParts(blocks: List<MioBlock>, range: IntRange): List<IntRange> = buildList {
    var i = range.first
    while (i <= range.last) {
        val start = i++
        if (blocks[start].kind == "tool") {
            while (i <= range.last && blocks[i].kind == "tool") i++
        }
        add(start until i)
    }
}

internal val LocalMioPauseProcess = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun MioProcessItems(count: Int, live: Boolean, keyFor: (Int) -> Int,
    inlineShort: Boolean = true, content: @Composable (Int) -> Unit) {
    // 短过程沿用对话页滚动，长过程与思考正文共用半屏高度上限。
    if (inlineShort && count <= 8) {
        repeat(count) { index -> key(keyFor(index)) { content(index) } }
        return
    }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (live) count else 0)
    val intent = remember(list) { AiChatFollowIntent() }
    val follow = if (live) rememberAiChatAutoFollow(list, intent = intent) else Modifier
    val parent = LocalMioPauseProcess.current
    val pause = remember(parent, intent) { { intent.readEarlier(); parent?.invoke(); Unit } }
    CompositionLocalProvider(LocalMioPauseProcess provides pause) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = windowHeightDp() * .5f).then(follow), state = list) {
            items(count, key = { keyFor(it) }) { content(it) }
            item(key = "process-end") { Spacer(Modifier.height(0.dp)) }
        }
    }
}

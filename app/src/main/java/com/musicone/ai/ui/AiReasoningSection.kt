package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key

/** 旧会话没有阶段数据，也使用新的摘要和详情过渡。 */
@Composable
internal fun AiReasoningSection(reasoning: String, thinking: Boolean, messageId: String, streaming: Boolean = thinking) {
    if (reasoning.isBlank() && !thinking) return
    key(messageId) { MioReasoning(MioBlock("reasoning", reasoning), thinking, streaming) }
}

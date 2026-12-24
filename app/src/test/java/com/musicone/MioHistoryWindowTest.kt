package com.musicone

import org.junit.Assert.assertEquals
import org.junit.Test

class MioHistoryWindowTest {
    private val messages = List(1000) { AiChatMessageUi("$it", "user", "消息") }

    @Test fun reopeningCachedConversationStartsAtRecentPage() {
        assertEquals(970, mioHistoryStart(messages, null))
        assertEquals(0, mioHistoryStart(messages.take(5), null))
        assertEquals(0, mioHistoryStart(emptyList(), null))
    }

    @Test fun bookmarkKeepsEarlierContextAndCanRequestMissingPage() {
        assertEquals(380, mioHistoryStart(messages, MioBookmark("400", 12, 700)))
        assertEquals(0, mioHistoryStart(messages, MioBookmark("missing", 12, 1100)))
    }

    @Test fun initialAnchorIsAfterEvenAnOversizedReply() {
        val reply = AiChatMessageUi("a", "assistant", "内容".repeat(20000),
            blocks = List(1000) { MioBlock("tool", "$it") })
        val state = AiAssistantUiState(hasEarlierMessages = true)
        assertEquals(3, mioChatTailIndex(state, listOf(messages.last(), reply)))
        assertEquals(0, mioChatTailIndex(AiAssistantUiState(), emptyList()))
    }

    @Test fun tailIncludesPendingAndErrorWithoutDoubleCountingActiveReply() {
        val state = AiAssistantUiState(running = true, error = "失败")
        val user = messages.take(1)
        assertEquals(3, mioChatTailIndex(state, user))
        val generating = state.copy(generatingTurnId = "turn")
        assertEquals(3, mioChatTailIndex(generating, user))
        assertEquals(3, mioChatTailIndex(generating, user + AiChatMessageUi("reply", "assistant", "回答", turnId = "turn")))
    }

    @Test fun longToolRunsAndMixedStepsKeepOriginalBlockIndices() {
        val calls = List(1000) { MioBlock("tool", "$it", failed = it == 21, interrupted = it == 500) }
        val blocks = listOf(MioBlock("text", "开头")) + calls + MioBlock("reasoning", "思考") + calls
        val parts = mioProcessParts(blocks, mioStages(blocks).last())
        assertEquals(listOf(1..1000, 1001..1001, 1002..2001), parts)
        assertEquals(blocks.drop(1), parts.flatMap { blocks.slice(it) })
    }
}

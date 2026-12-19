package com.musicone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MioConversationTest {
    @Test fun onlyLatestStageFollowsStreaming() {
        val blocks = listOf(MioBlock("reasoning","规划"), MioBlock("text","已找到歌曲"),
            MioBlock("tool","查看",tool="search_tracks"), MioBlock("reasoning","整理"))
        val stages = mioStages(blocks)
        assertEquals(listOf(0..0, 1..1, 2..3), stages)
        assertEquals(listOf(false,false,true), stages.map { it.isLiveMioStage(true,blocks.lastIndex) })
        assertFalse(stages.last().isLiveMioStage(false,blocks.lastIndex))
        assertFalse(stages.last().isLiveMioStage(true,blocks.size))
    }

    @Test fun nestedFailuresRemainVisibleEvenWhenOutputIsTruncated() {
        val source = JSONObject().put("message","搜索受限").put("retriesExhausted",true)
        val output = JSONObject().put("sourceResults",JSONArray().put(source))
            .put("message","分页说明").put("retriesExhausted",true).put("data","a".repeat(5000))
        val block = MioBlock("tool","搜索",tool="search_tracks",started=1).finish(output)
        assertEquals("搜索受限",block.notice)
        assertEquals(4096,block.output.length)
        assertEquals(block,JSONArray().put(block.json()).mioBlocks().single())
    }

    @Test fun legacySearchErrorsMoveToDetailsAndKeepOtherResults() {
        val hint = "所用音源及会员资格见各sourceResults；后续使用对应sourceId和nextCursor分页"
        val failure = "route_search_tracks 失败，已重试3次：搜索受限。已停止此操作。"
        val row = AiChatMessageUi("a","assistant","推荐",progressSteps=listOf(hint,failure),
            blocks=listOf(MioBlock("tool","搜索",tool="search_tracks"),MioBlock("text","推荐")),
            result=listOf(hint,failure,"保留内容").joinToString("\n\n"))
        val restored = row.toAiJson().toAiMessage()
        assertEquals("保留内容",restored.result)
        assertEquals(failure,restored.blocks.first().notice)
        assertEquals(restored,restored.toAiJson().toAiMessage())
        assertEquals(row.result,row.copy(isNativeReceipt=true).toAiJson().toAiMessage().result)
    }

    @Test fun sendUsesNewRowsAndKeepsPublishedCards() {
        val old = AiChatMessageUi("old","assistant","",
            playlist = MusicPlaylist("p",MusicSource.LOCAL,"歌单","","",0,0L,0L,"",emptyList()),
            draftCard = AiPlayerDraftCardUi("d","草稿"), images = listOf("cover"))
        val user = AiChatMessageUi("u","user","下一首",turnId="turn")
        val sent = listOf(old,user)
        val frame = mioVisibleFrame(sent,listOf(old),ready=true,flying=false)
        assertSame(sent,frame)
        val pending = mioReplyRows(frame,"turn",null)
        assertSame(old,pending.first())
        assertEquals(listOf("old","u","turn"), pending.map { it.id })
        val tool = AiChatMessageUi("turn","assistant","",blocks=listOf(MioBlock("tool","查找",tool="search_tracks",started=1)))
        val live = mioReplyRows(sent + tool,"turn","turn")
        assertEquals(pending.map { it.id },live.map { it.id })
        assertSame(tool,live.last())
        assertSame(old,live.first())
        assertEquals(2,sent.size)
    }

    @Test fun historyWaitsForPreparationAndWelcomeKeepsTheFirstFrame() {
        val old = listOf(AiChatMessageUi("u","user","你好"))
        val page = listOf(AiChatMessageUi("prev","assistant","上一页")) + old
        assertSame(old,mioVisibleFrame(page,old,true,false))
        assertSame(page,mioVisibleFrame(page,page,true,false))
        assertTrue(mioVisibleFrame(old,emptyList(),true,true).isEmpty())
        assertSame(old,mioVisibleFrame(old,emptyList(),true,false))
        val slide = MioWelcomeFlight().apply { slideOut() }
        assertTrue(slide.sliding && slide.flying)
        val bubble = MioWelcomeFlight().apply { begin(2,180f) }
        assertTrue(bubble.flying && !bubble.sliding && bubble.selected == 2)
    }

    @Test fun chineseInstructionsSeparateReportsFromDiagnostics() {
        val prompt = aiSystemPrompt(AiProvider.DEEPSEEK)
        assertTrue(prompt.contains("阶段性成果"))
        assertTrue(prompt.contains("细节留在工具记录里"))
        assertTrue(prompt.contains("不必每次都以提问收尾"))
    }

    @Test fun welcomeAndFirstRowHandOffWithoutAnEmptyFrame() {
        val sent = listOf(AiChatMessageUi("first", "user", "听点爵士"))
        assertFalse(mioWelcomeVisible(ready=false, flying=false, empty=true, running=false))
        assertTrue(mioWelcomeVisible(ready=true, flying=false, empty=true, running=false))
        for (running in listOf(true, false)) {
            for (flying in listOf(true, false)) {
                val rows = mioVisibleFrame(sent, emptyList(), ready=true, flying=flying)
                val welcome = mioWelcomeVisible(true, flying, rows.isEmpty(), running)
                assertEquals(flying, welcome)
                assertTrue(welcome xor rows.isNotEmpty())
            }
        }
    }
}

package com.musicone

import org.json.JSONArray
import org.json.JSONObject

/** 仅给前端使用。工具内容不会被拼回模型消息，也不修改请求的历史前缀。 */
internal data class MioBlock(
    val kind: String, val body: String, val elapsed: Long = 0, val tool: String = "",
    val input: String = "", val output: String = "", val media: List<String> = emptyList(),
    val failed: Boolean = false, val started: Long = 0, val interrupted: Boolean = false,
    val notice: String = ""
) {
    fun json() = JSONObject().put("kind",kind).put("body",body).put("elapsed",elapsed).apply {
        if (notice.isNotBlank()) put("notice",notice)
        if (tool.isNotBlank()) {
            put("tool",tool).put("input",input).put("output",output).put("media",JSONArray(media))
            put("failed",failed).put("interrupted",interrupted || started > 0)
        }
    }
}

internal fun JSONArray?.mioBlocks() = this?.objects().orEmpty().map { block ->
    val images = block.optJSONArray("media")
    MioBlock(block.getString("kind"),block.optString("body"),block.optLong("elapsed"),block.optString("tool"),
        block.optString("input"),block.optString("output"),(0 until (images?.length() ?: 0)).map { images!!.getString(it) },
        block.optBoolean("failed"),interrupted = block.optBoolean("interrupted"), notice = block.optString("notice"))
}

internal fun mioReplyBlocks(text: String, reasoning: String, elapsed: Long) = buildList {
    if (reasoning.isNotBlank()) add(MioBlock("reasoning",reasoning,elapsed))
    if (text.isNotBlank()) add(MioBlock("text",text))
}

internal fun mioToolMedia(result: JSONObject): List<String> = buildList {
    result.optJSONArray("shots")?.objects()?.forEach { it.optional("imageId")?.let(::add) }
    result.optJSONArray("imageIds")?.let { ids -> for (i in 0 until ids.length()) add(ids.getString(i)) }
    result.optional("imageId")?.let(::add)
    result.optional("videoId")?.let(::add)
}.distinct()

internal fun mioToolStart(call: AiToolCall, title: String): MioBlock {
    val args = runCatching { JSONObject(call.arguments) }.getOrNull()
    val target = listOf("id","query","target","draftId","section","name","sourceId","trackRef").firstNotNullOfOrNull {
        args?.optional(it)
    }
    val label = mioMediaNames[call.name] ?: title.removeSuffix("…").removePrefix("正在")
    return MioBlock("tool",listOfNotNull(label,target?.take(80)).joinToString(" · "),tool=call.name,
        input=call.arguments.take(4096),started=System.nanoTime())
}

internal fun MioBlock.finish(result: JSONObject) = copy(elapsed=(System.nanoTime()-started)/1_000_000,
    notice=aiExhaustedToolFailures(result).joinToString("\n"),
    started=0, output=result.toString().take(4096), media=mioToolMedia(result),
    failed=aiToolResultFailed(result) || result.optString("status") == "unavailable",
    interrupted=result.optString("status") == "paused")

/** 新正文到达后，上一段仍能手动展开，但不再跟随后续的流式状态。 */
internal fun IntRange.isLiveMioStage(streaming: Boolean, lastIndex: Int) = streaming && last == lastIndex

/** 普通正文是阶段边界，只把相邻的思考和工具合在一起。 */
internal fun mioStages(blocks: List<MioBlock>): List<IntRange> = buildList {
    var start = 0
    blocks.forEachIndexed { i, block ->
        if (block.kind == "text") {
            if (start < i) add(start until i)
            add(i..i)
            start = i+1
        }
    }
    if (start < blocks.size) add(start until blocks.size)
}

/** 旧会话把工具提示同时存进了步骤和回答尾部，恢复时只迁移重复的提示，保留正常回执。 */
internal fun AiChatMessageUi.restoreMioToolNotices(): AiChatMessageUi {
    val tail = result ?: return this
    if (role != "assistant" || isNativeReceipt || receipt != null || blocks.isEmpty()) return this
    val restored = blocks.toMutableList()
    val remaining = tail.split("\n\n").filterNot { part ->
        when {
            part.startsWith("原生联网失败，已重试") -> {
                restored.add(MioBlock("tool","原生联网",tool="web_search",failed=true,output=part))
                true
            }
            part !in progressSteps -> false
            part.startsWith("所用音源及会员资格见各sourceResults") -> true
            else -> {
                val name = part.substringBefore(" 失败，").removePrefix("route_")
                val index = restored.indexOfLast { it.kind == "tool" && part in it.output }
                    .takeIf { it >= 0 } ?: restored.indexOfLast { it.kind == "tool" && it.tool == name }
                if (index >= 0) {
                    val old = restored[index]
                    restored[index] = old.copy(notice = listOf(old.notice,part).filter(String::isNotBlank).joinToString("\n"))
                }
                index >= 0
            }
        }
    }
    return copy(result = remaining.joinToString("\n\n").ifBlank { null }, blocks = restored)
}

package com.musicone

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun MioTranscript(message: AiChatMessageUi, streaming: Boolean, preview: (String) -> Unit) {
    val blocks = message.blocks
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (range in mioStages(blocks)) key(message.id,range.first) {
            val first = blocks[range.first]
            val live = range.isLiveMioStage(streaming, blocks.lastIndex)
            if (first.kind == "text") MioPartEntrance(range.first, "text-${range.first}") {
                AiMarkdown(first.body,streaming=live,onPreviewImage=preview)
            } else {
                val group = blocks.subList(range.first, range.last + 1)
                val tools = group.count { it.kind == "tool" }
                val thoughts = group.count { it.kind == "reasoning" }
                var overrideOpen by rememberSaveable { mutableStateOf<Boolean?>(null) }
                val open = overrideOpen ?: live
                val title = when {
                    thoughts > 0 && tools > 0 -> "思考与 $tools 次工具调用"
                    thoughts > 1 -> "思考过程（${thoughts} 段）"
                    thoughts == 1 -> "思考过程"
                    else -> "$tools 次工具调用"
                }
                Column(rememberMioStageAnchor()) {
                    MioPartEntrance(range.first, "stage-${range.first}") {
                        MioProcessRow(Icons.Rounded.Layers,title,open,major=true,
                            elapsed=group.sumOf { it.elapsed },
                            summary=if (open) "收起" else "展开", onClick={ overrideOpen = !open })
                    }
                    MioReveal(open) {
                        MioBranch {
                            val parts = remember(blocks, range) { mioProcessParts(blocks, range) }
                            MioProcessItems(parts.size, live, { parts[it].first }) { index ->
                                val part = parts[index]
                                val position = part.first
                                val block = blocks[position]
                                if (block.kind == "tool") {
                                    MioToolGroup(position, blocks.subList(position, part.last + 1), live, preview)
                                } else {
                                    MioPartEntrance(position, "thought-$position") {
                                        MioReasoning(block, live && message.isThinking && position == range.last, live)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MioBranch(content: @Composable ColumnScope.() -> Unit) {
    val color = MaterialTheme.colorScheme.primary.copy(alpha=.28f)
    Column(Modifier.fillMaxWidth().drawBehind {
        val x = 10.dp.toPx()
        drawLine(color,Offset(x,0f),Offset(x,size.height),1.dp.toPx())
    }.padding(start=19.dp,top=3.dp,bottom=3.dp),content=content)
}

@Composable
internal fun MioReasoning(block: MioBlock, busy: Boolean, streaming: Boolean = busy) {
    var overrideOpen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open = overrideOpen ?: streaming
    val summary = block.body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(160)
    Column {
        MioProcessRow(Icons.Rounded.Lightbulb,if (busy) "正在思考" else "思考过程",open,
            busy=busy,elapsed=block.elapsed,summary=summary,hideSummary=open,onClick={ overrideOpen = !open })
        MioReveal(open) {
            val clipboard = LocalClipboardManager.current
            val scroll = rememberScrollState()
            val follow = rememberAiScrollAutoFollow(scroll,busy)
            Column(Modifier.fillMaxWidth().padding(start=20.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha=.32f)).padding(horizontal=12.dp,vertical=6.dp)) {
                TextButton({ clipboard.setText(AnnotatedString(block.body)) },Modifier.align(Alignment.End).height(36.dp)) { Text("复制") }
                Column(Modifier.fillMaxWidth().heightIn(max=windowHeightDp()*.5f).then(follow).verticalScroll(scroll)) {
                    AiMarkdown(block.body,small=true,streaming=busy)
                }
            }
        }
    }
}

@Composable
private fun MioToolGroup(start: Int, calls: List<MioBlock>, streaming: Boolean, preview: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(true) }
    val running = streaming && calls.last().started > 0
    val failed = calls.count { it.failed }
    val text = when {
        failed > 0 -> "${calls.size} 次调用，$failed 次失败"
        running -> "正在执行工具 · ${calls.size}"
        calls.any { it.interrupted || it.started > 0 } -> "${calls.size} 次调用，部分已中断"
        else -> "执行了 ${calls.size} 次工具调用"
    }
    Column {
        MioPartEntrance(start, "group-$start") {
            MioProcessRow(Icons.Rounded.DoneAll,text,open,busy=running,failed=failed>0,
                elapsed=calls.sumOf { it.elapsed },started=calls.last().started,onClick={ open = !open })
        }
        MioReveal(open) {
            MioBranch {
                MioProcessItems(calls.size, streaming, { start + it }, inlineShort = false) { i ->
                    val block = calls[i]
                    MioPartEntrance(start+i, "call-${start+i}") {
                        val active = streaming && block.started > 0
                        var details by rememberSaveable { mutableStateOf(false) }
                        Column {
                            MioProcessRow(mioIcon(block.tool),block.body,details,busy=active,failed=block.failed,
                                elapsed=block.elapsed,started=block.started,onClick={ details = !details })
                            MioReveal(details) {
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha=.32f)).padding(12.dp)
                                    .heightIn(max=windowHeightDp()*.42f).verticalScroll(rememberScrollState())) {
                                    val output = block.output.ifBlank { if (active) "等待结果…" else "已中断" }
                                    if (block.notice.isNotBlank()) Text(block.notice,
                                        style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.error)
                                    Text("${block.tool}\n${block.input}\n\n$output",style=MaterialTheme.typography.bodySmall,
                                        fontFamily=FontFamily.Monospace)
                                }
                            }
                            if (block.media.isNotEmpty()) MioEntrance("result-${start+i}") {
                                BoxWithConstraints(Modifier.widthIn(max=260.dp).fillMaxWidth().padding(start=22.dp,bottom=6.dp)) {
                                    AiBubbleImageGrid(block.media,maxWidth,preview)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun mioIcon(tool: String): ImageVector = when {
    tool == "player_record" -> Icons.Rounded.Videocam
    tool.contains("video") -> Icons.Rounded.Movie
    tool == "crop_image" -> Icons.Rounded.Crop
    tool.contains("image") || tool == "player_snapshot" -> Icons.Rounded.Image
    tool.contains("search") -> Icons.Rounded.Search
    tool.contains("player") -> Icons.Rounded.Tune
    tool.contains("playlist") -> Icons.Rounded.QueueMusic
    else -> Icons.Rounded.Build
}

@Composable
private fun MioProcessRow(icon: ImageVector, label: String, expanded: Boolean,
    major: Boolean=false, busy: Boolean=false, failed: Boolean=false, elapsed: Long=0L, started: Long=0L,
    summary: String="", hideSummary: Boolean=false, onClick: () -> Unit) {
    val motion = LocalMioMotion.current
    val pauseProcess = LocalMioPauseProcess.current
    val palette = MaterialTheme.colorScheme
    val ink = if (failed) palette.error else if (major) palette.onPrimaryContainer else palette.onSurfaceVariant
    val muted = ink.copy(alpha=.72f)
    val rotate by animateFloatAsState(if (expanded) 180f else 0f, musicMotion(220),label="步骤箭头")
    val reduce = ExperiencePreferences.options.reduceMotion
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
        .background(if (major) palette.primaryContainer.copy(alpha=.67f) else Color.Transparent)
        .clickable(onClickLabel=if(expanded) "收起$label" else "展开$label") { pauseProcess?.invoke(); motion?.onToggle?.invoke(); onClick() }
        .heightIn(min=36.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(15.dp),contentAlignment=Alignment.Center) {
            if (busy && !reduce) CircularProgressIndicator(Modifier.fillMaxSize(),strokeWidth=1.5.dp)
            else Icon(if (failed) Icons.Rounded.ErrorOutline else icon,null,Modifier.fillMaxSize(),
                tint=if (failed) palette.error else palette.primary)
        }
        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
            val style = MaterialTheme.typography.labelMedium
            val brush = if (busy && !reduce) {
                val phase by rememberInfiniteTransition(label="工具处理中").animateFloat(0f,1f,
                    infiniteRepeatable(tween(1450,easing=LinearEasing)),label="文字扫光")
                val x = (phase*420-100)*androidx.compose.ui.platform.LocalDensity.current.density
                Brush.horizontalGradient(listOf(ink,palette.primary,ink),x,x+90*androidx.compose.ui.platform.LocalDensity.current.density)
            } else null
            Text(label,style=if (brush==null) style.copy(color=ink) else style.copy(brush=brush),
                maxLines=1,overflow=TextOverflow.Ellipsis)
            MioReveal(!hideSummary && summary.isNotBlank(),Modifier.weight(1f),resize=false) {
                Text(" · $summary",style=style,color=muted,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        MioReveal(elapsed>0 || busy && started>0,resize=false) {
            var extra by remember(started) { mutableLongStateOf(0L) }
            LaunchedEffect(started,busy) {
                if (busy && started>0) while (true) { extra=(System.nanoTime()-started)/1_000_000; delay(100) }
            }
            Text("%.1f 秒".format((elapsed+extra)/1000f),color=muted,style=MaterialTheme.typography.labelSmall)
        }
        Icon(Icons.Rounded.ExpandMore,null,Modifier.size(16.dp).rotate(rotate),tint=muted)
    }
}

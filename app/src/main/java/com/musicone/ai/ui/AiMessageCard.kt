package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp

@Composable
internal fun AiMessageCard(message: AiChatMessageUi, progress: String? = null, onPlayTrack: (MusicTrack) -> Unit = {},
    onOpenPlaylist: (MusicPlaylist) -> Unit = {}, streaming: Boolean = false,
    animateCards: Boolean = false, onCardsEntered: () -> Unit = {}, onPreviewImage: (String) -> Unit = {},
    onTrialDraft: (String) -> Unit = {}) {
    val animateThisMount = remember(message.id) { animateCards }
    val preparer = rememberAiMarkdownPreparer()
    val readyAtEntry = remember(message, preparer) { preparer.ready(listOf(message)) }
    val prepared by produceState(readyAtEntry || streaming, message, preparer, streaming) {
        if (!streaming && !readyAtEntry) preparer.prepare(listOf(message))
        value = true
    }
    if (!streaming && !prepared) {
        // 猛滑到还没预热的历史消息时先显示小菊花，排完直接出富文本，避免从纯文本闪变成富文本。
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterStart) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 1.5.dp)
        }
        return
    }
    val user = message.role == "user"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        if (user) BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            AiUserBubble(message.text, aiUserBubbleMaxWidth(maxWidth), images = message.images, onPreviewImage = onPreviewImage)
        } else Column(Modifier.fillMaxWidth()) {
            val structured = message.blocks.isNotEmpty()
            if (structured) MioTranscript(message,streaming,onPreviewImage)
            else AiReasoningSection(message.reasoning, message.isThinking, message.id, streaming)
            val receiptDetails = message.receipt != null || (message.isNativeReceipt && !message.result.isNullOrBlank())
            if (!structured && (!progress.isNullOrBlank() || message.progressSteps.isNotEmpty()) || receiptDetails)
                AiExecutionSection(progress, message.progressSteps, message.id, streaming = streaming, hasDetails = receiptDetails, details = {
                        message.receipt?.let { AiChangeDetails(it.groups, it.summary) }
                            ?: message.result?.takeIf { message.isNativeReceipt && it.isNotBlank() }?.let {
                                // 兼容旧版纯文本回执，直接逐行显示，不走 Markdown 解析。
                                Text(it, style = MaterialTheme.typography.bodyMedium)
                            }
                    })
            val hasDisclosure = message.reasoning.isNotBlank() || message.isThinking ||
                !progress.isNullOrBlank() || message.progressSteps.isNotEmpty() || receiptDetails
            val hasCards = message.tracks.isNotEmpty() || message.playlist != null ||
                message.images.isNotEmpty() || message.draftCard != null
            val hasBody = !structured && message.text.isNotBlank() ||
                message.receipt == null && !message.isNativeReceipt && !message.result.isNullOrBlank() ||
                hasCards
            if (hasBody) Column(Modifier.padding(top = if (hasDisclosure) 12.dp else 0.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!structured && message.text.isNotBlank()) AiMarkdown(message.text, streaming = streaming, onPreviewImage = onPreviewImage)
            if (message.receipt == null && !message.isNativeReceipt)
                message.result?.takeIf { it.isNotBlank() }?.let { MioEntrance("result") { AiMarkdown(it, onPreviewImage = onPreviewImage) } }
            if (hasCards) {
                val cards: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (message.images.isNotEmpty()) MioEntrance("images") {
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                AiBubbleImageGrid(message.images, maxWidth, onPreviewImage)
                            }
                        }
                        message.draftCard?.let { MioEntrance("draft") { AiPlayerDraftCard(it, onPreviewImage, onTrialDraft) } }
                        message.tracks.forEach { track -> MioEntrance("track-${track.id}") { AiTrackCard(track, onPlayTrack) } }
                        message.playlist?.let { MioEntrance("playlist") { AiPlaylistCard(it, onOpenPlaylist) } }
                    }
                }
                // 刚生成的新卡片播一次入场动画，历史消息或已经看过的直接显示，不重复播动画。
                SideEffect { onCardsEntered() }
                if (LocalMioMotion.current == null && animateThisMount && !ExperiencePreferences.options.reduceMotion) SearchResultEntrance(cards) else cards()
            }
            }
        }
    }
}

@Composable
internal fun AiExecutionSection(progress: String?, progressSteps: List<String> = emptyList(), messageId: String = "pending",
    streaming: Boolean = !progress.isNullOrBlank(), hasDetails: Boolean = false, details: @Composable () -> Unit = {}) {
    var overrideOpen by rememberSaveable(messageId) { mutableStateOf<Boolean?>(null) }
    val stepsExpanded = overrideOpen ?: streaming
    Column(Modifier.fillMaxWidth()) {
        if (progressSteps.isNotEmpty() || !progress.isNullOrBlank() || hasDetails) {
            AiDisclosureRow("执行步骤", stepsExpanded, busy = !progress.isNullOrBlank(), onClick = { overrideOpen = !stepsExpanded })
            MioReveal(stepsExpanded) {
                val steps = remember(progressSteps) { progressSteps.filter(String::isNotBlank) }
                val count = steps.size + if (hasDetails || !progress.isNullOrBlank()) 1 else 0
                MioProcessItems(count, streaming, { it }, inlineShort = false) { index ->
                    Column(Modifier.padding(start = 12.dp, top = if (index == 0) 0.dp else 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (index < steps.size) {
                            Text(steps[index], style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            if (!progress.isNullOrBlank()) Text(progress, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (hasDetails) details()
                        }
                    }
                }
            }
        }
    }
}

/** 执行步骤复用紧凑行高与箭头旋转，保留减少动态效果设置。 */
@Composable
internal fun AiDisclosureRow(label: String, expanded: Boolean, busy: Boolean = false, onClick: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f,
        animationSpec = if (ExperiencePreferences.options.reduceMotion) snap() else musicMotion(220),
        label = "AI 展开箭头")
    Row(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(8.dp))
        .clickable(role = Role.Button, onClickLabel = if (expanded) "收起$label" else "展开$label", onClick = onClick)
        .semantics(mergeDescendants = true) { stateDescription = if (expanded) "已展开" else "已收起" }
        .padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp)
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Rounded.ExpandMore, contentDescription = null,
            modifier = Modifier.size(18.dp).rotate(rotation), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

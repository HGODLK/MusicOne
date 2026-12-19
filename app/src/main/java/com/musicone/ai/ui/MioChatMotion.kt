package com.musicone

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

/** 沿用 DeskOne 的单次入场规则，起点改为聊天视口下沿。历史、分页、流式增量不重播。 */
internal class MioEntranceMemory(initial: List<AiChatMessageUi>, val onToggle: () -> Unit = {}, val bottom: () -> Float) {
    private val history = mutableSetOf<String>()
    private val seen = mutableSetOf<String>()
    init { restore(initial) }
    fun restore(messages: List<AiChatMessageUi>) { history.addAll(messages.map { it.id }) }
    fun claim(id: String, unit: String) = id !in history && seen.add("$id/$unit")
}

internal val LocalMioMotion = staticCompositionLocalOf<MioEntranceMemory?> { null }
internal val LocalMioMessage = staticCompositionLocalOf { "" }

@Composable
internal fun MioEntrance(unit: String, content: @Composable () -> Unit) {
    val memory = LocalMioMotion.current
    val id = LocalMioMessage.current
    val enter = remember(memory,id,unit) { memory?.claim(id,unit) == true && !ExperiencePreferences.options.reduceMotion }
    if (!enter || memory == null) { content(); return }
    val progress = remember(memory,id,unit) { Animatable(0f) }
    var distance by remember(memory,id,unit) { mutableFloatStateOf(-1f) }
    LaunchedEffect(progress) {
        progress.animateTo(1f,musicMotion(300))
    }
    Box(Modifier.onGloballyPositioned {
        if (distance < 0) distance = (memory.bottom()-it.positionInRoot().y).coerceAtLeast(0f)
    }.graphicsLayer {
        alpha = progress.value
        translationY = distance.coerceAtLeast(0f)*(1f-progress.value)
    }, propagateMinConstraints = true) { content() }
}

/** 只给实际显示过占位提示的行做交接，流式文字和工具状态变化不切换内容。 */
@Composable
internal fun MioReplyEntrance(pending: Boolean, progress: String?, content: @Composable () -> Unit) {
    val id = LocalMioMessage.current
    val startedPending = remember(id) { pending }
    MioEntrance("message") {
        if (!startedPending || ExperiencePreferences.options.reduceMotion) {
            if (pending) AiExecutionSection(progress ?: "正在准备回复", messageId = id) else content()
        } else {
            AnimatedContent(
                targetState = if (pending) progress ?: "正在准备回复" else null,
                contentKey = { it == null },
                transitionSpec = {
                    (mioEnter() togetherWith fadeOut(musicMotion(190)))
                        .using(SizeTransform { _, _ -> musicMotion(240) })
                },
                label = "Mio 首段回复"
            ) { prompt ->
                if (prompt != null) AiExecutionSection(prompt, messageId = id) else content()
            }
        }
    }
}

@Composable
internal fun MioPartEntrance(index: Int, unit: String, content: @Composable () -> Unit) {
    // 首个内容沿用待回复行的入场进度，禁止交接时二次归零。
    if (index == 0) content() else MioEntrance(unit, content)
}

internal fun mioEnter() = fadeIn(musicMotion(220)) + slideInVertically(musicMotion(260)) { it/3 }
internal fun mioExit() = fadeOut(musicMotion(160)) + slideOutVertically(musicMotion(190)) { it/3 }

@Composable
internal fun MioReveal(visible: Boolean, modifier: Modifier = Modifier, resize: Boolean = true, content: @Composable () -> Unit) {
    val reduce = ExperiencePreferences.options.reduceMotion
    AnimatedVisibility(visible,modifier,
        enter = if (reduce) EnterTransition.None else if (resize) mioEnter()+expandVertically(musicMotion(240)) else mioEnter(),
        exit = if (reduce) ExitTransition.None else if (resize) mioExit()+shrinkVertically(musicMotion(180)) else mioExit()
    ) { content() }
}

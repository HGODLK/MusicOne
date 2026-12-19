package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.collect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiChatScreen(state: AiAssistantUiState, onAction: (AiUiAction) -> Unit,
    onPlayTrack: (MusicTrack) -> Unit, modifier: Modifier, bottomInset: Dp,
    onOpenPlaylist: (MusicPlaylist) -> Unit = {}, header: @Composable () -> Unit = {}) {
    val backdrop = rememberGraphicsLayer()
    val composerBackdrop = LocalAiComposerBackdrop.current
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current
    val bottomClearance = rememberAiBottomClearance(bottomInset)
    val presentation = remember(state.currentConversationId) { AiVisibleMessagesCache() }
    val projectedMessages = remember(state.currentConversationId, state.messages) { presentation.update(state.messages) }
    val shownCards = remember(state.currentConversationId) {
        state.messages.filter { it.playlist != null || it.tracks.isNotEmpty() || it.draftCard != null || (it.role != "user" && it.images.isNotEmpty()) }
            .mapTo(mutableSetOf()) { it.id }
    }
    val preparer = rememberAiMarkdownPreparer()
    val reading = remember(state.currentConversationId) { MioReadingPosition(state.currentConversationId) }
    var initialPrepared by remember(state.currentConversationId, preparer) {
        mutableStateOf(reading.target == null && preparer.ready(projectedMessages.takeLast(6)))
    }
    var preparedMessages by remember(state.currentConversationId, preparer) {
        mutableStateOf(if (initialPrepared) projectedMessages else emptyList())
    }
    val listState = remember(state.currentConversationId) {
        LazyListState(firstVisibleItemIndex = (projectedMessages.lastIndex +
            if (state.hasEarlierMessages) 1 else 0).coerceAtLeast(0))
    }
    val intent = reading.intent
    val flight = remember(listState) { MioWelcomeFlight() }
    // 列表内容和欢迎项共用一次读取，旧列表重测时不能提前移除飞行中的气泡。
    val flying = flight.flying
    val messages = mioVisibleFrame(projectedMessages, preparedMessages, initialPrepared, flying)
    LaunchedEffect(flight, flying) {
        if (flying) {
            flight.run()
            if (preparedMessages.isNotEmpty()) listState.requestScrollToItem(0)
        } else if ((flight.sliding || flight.selected >= 0) && projectedMessages.isEmpty()) {
            flight.reset()
        }
    }
    RememberMioBookmark(reading, listState, messages, state.messages.size, initialPrepared)
    val motion = remember(listState) { MioEntranceMemory(projectedMessages, intent::readEarlier) {
        composerBackdrop?.bounds?.top?.takeIf { it > 0f } ?: bounds.bottom
    } }
    val autoFollow = rememberAiChatAutoFollow(
        listState, intent = intent,
        firstMessageId = state.messages.firstOrNull()?.id,
        lastUserMessageId = state.messages.lastOrNull { it.role == "user" }?.id,
    )
    // 会话 ID 变化会重置 initialPrepared，必须纳入 key 确保预热协程必定重新触发。
    LaunchedEffect(state.currentConversationId, projectedMessages, preparer, state.loadingEarlierMessages, state.error, flying) {
        if (flying) {
            if (!flight.sliding) projectedMessages.firstOrNull()?.takeIf { it.role == "user" }?.let { motion.restore(listOf(it)) }
            preparedMessages = projectedMessages
            return@LaunchedEffect
        }
        if (!initialPrepared) {
            if (reading.needPage(state) { onAction(AiUiAction.LoadEarlierMessages) }) return@LaunchedEffect
            val index = projectedMessages.indexOfFirst { it.id == reading.target?.id }
            preparer.prepare(if (index < 0) projectedMessages.takeLast(6) else projectedMessages.subList(index, minOf(index + 6, projectedMessages.size)))
            motion.restore(projectedMessages)
            shownCards.addAll(projectedMessages.map { it.id })
            preparedMessages = projectedMessages
            reading.restore(listState, index, state.hasEarlierMessages)
            initialPrepared = true
        } else if (preparedMessages.isNotEmpty() && projectedMessages.firstOrNull()?.id != preparedMessages.first().id) {
            val added = projectedMessages.indexOfFirst { it.id == preparedMessages.first().id }
            if (added > 0) {
                preparer.prepare(projectedMessages.subList((added - 4).coerceAtLeast(0), added))
                motion.restore(projectedMessages.take(added))
                shownCards.addAll(projectedMessages.take(added).map { it.id })
            }
        }
        preparedMessages = projectedMessages
    }
    val pagingState by rememberUpdatedState(state)
    val pagingAction by rememberUpdatedState(onAction)
    val pagingLayoutReady by rememberUpdatedState(messages.size == projectedMessages.size && initialPrepared)
    LaunchedEffect(listState) {
        var requestedAtSize = -1
        // 只有用户往上翻历史时才触发加载上一页，避免自动滚动路过顶部时误触发。
        snapshotFlow { Triple(listState.firstVisibleItemIndex,
            listState.isScrollInProgress && listState.lastScrolledBackward, pagingState.messages.size) }
            .collect { (first, scrolling, size) ->
                if (scrolling && pagingLayoutReady && first <= 3 && pagingState.hasEarlierMessages &&
                    !pagingState.loadingEarlierMessages && requestedAtSize != size) {
                    requestedAtSize = size
                    pagingAction(AiUiAction.LoadEarlierMessages)
                }
            }
    }
    val welcome = mioWelcomeVisible(initialPrepared, flying, messages.isEmpty(), state.running)
    val suggestions = if (welcome) key(state.currentConversationId) {
        rememberMioSuggestions(state.webEnabled, flying)
    } else emptyList()
    if (!initialPrepared || (welcome && suggestions.isEmpty())) {
        // 首屏未就绪时保持页面背景，顶栏、正文和输入框同帧挂载。
        Box(modifier.fillMaxSize())
        return
    }
    val activeAssistant = if (state.generatingTurnId != null) {
        messages.lastOrNull { it.role == "assistant" && it.turnId == state.generatingTurnId && !it.isNativeReceipt }?.id
    } else messages.lastOrNull()?.takeIf { it.role == "assistant" }?.id
    val streamingId = activeAssistant.takeIf { state.generatingTurnId != null }
    val rows = mioReplyRows(messages, state.generatingTurnId.takeIf { state.running && !flying }, activeAssistant)
    val viewport = remember(listState) { MioStageViewport(listState, intent) { bounds.top + listState.layoutInfo.beforeContentPadding } }
    var previewImage by remember(state.currentConversationId) { mutableStateOf<AiImagePreviewRequest?>(null) }
    CompositionLocalProvider(
        LocalMiniPlayerGlassSampling provides rememberMiniPlayerGlassSampling(backdrop),
        LocalAiImagePreview provides { previewImage = it },
        LocalMioMotion provides motion,
        LocalMioViewport provides viewport,
    ) {
    Box(modifier.fillMaxSize()) {
    SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
        val pageBottom = bottomClearance()
        val loose = constraints.copy(minHeight = 0, minWidth = 0)
        // 玻璃顶栏铺满整屏，聊天正文和输入框仍保持 800dp 阅读宽度与 16dp 边距。
        val readingInset = with(density) { aiChatReadingInset(constraints.maxWidth.toDp()) }
        val composer = subcompose("composer") {
            val samplingLayer = composerBackdrop?.layer ?: backdrop
            CompositionLocalProvider(LocalMiniPlayerGlassSampling provides rememberMiniPlayerGlassSampling(samplingLayer)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = AiReadingWidth).fillMaxWidth().padding(horizontal = AiReadingMargin)) {
                        AiChatComposer(state, { action ->
                            if (action == AiUiAction.Send && state.messages.isEmpty() && !flight.flying &&
                                state.pendingPlan == null && !ExperiencePreferences.options.reduceMotion) flight.slideOut()
                            onAction(action)
                        }, samplingLayer, bounds, Modifier.padding(bottom = 8.dp),
                            onPreviewImage = { previewImage = AiImagePreviewRequest(it) })
                    }
                }
            }
        }.map { it.measure(loose) }
        val composerHeight = composer.maxOfOrNull { it.height } ?: 0
        val effectiveComposerHeight = maxOf(with(density) { composerHeight.toDp() }, AiChatDefaultComposerHeight)
        val toolbar = subcompose("header") {
            val dark = MaterialTheme.colorScheme.background.luminance() < .5f
            val headerGlass = if (dark) MaterialTheme.colorScheme.surface.copy(alpha = .78f) else Color.White.copy(alpha = .76f)
            val headerFallback = if (dark) MaterialTheme.colorScheme.surface else Color.White
            // 顶栏玻璃整条铺满屏幕，含状态栏；浅色用纯净半透白保留模糊且不泛紫，内容从下方滚过。
            MusicOneBackdropGlass(
                backdrop, bounds, Modifier.fillMaxWidth(), RectangleShape,
                containerColor = headerGlass, fallbackColor = headerFallback, border = null,
            ) {
                Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.Center) {
                    // 12dp 上边距与根层统一返回按钮同高；左右 24dp 是原阅读列的 16dp 加按钮自身 8dp。
                    Box(Modifier.widthIn(max = AiReadingWidth).fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp)) { header() }
                }
            }
        }.map { it.measure(loose) }
        val headerHeight = toolbar.maxOfOrNull { it.height } ?: 0
        val chat = subcompose("messages") {
        LazyColumn(Modifier.fillMaxSize().then(autoFollow).onGloballyPositioned { bounds = it.boundsInRoot() }
            .aiChatBackdrop(backdrop, { bounds }, composerBackdrop), state = listState, userScrollEnabled = !flying,
            // 列表本身保持整屏，为顶栏玻璃提供整屏采样背景；正文用左右留白回到阅读宽度。
            // 底部预留好消息框默认高度，避免首开滑入或动态测量时差挤压信息流导致瞬移。
            contentPadding = PaddingValues(start = readingInset, end = readingInset,
                top = with(density) { headerHeight.toDp() } + 24.dp,
                bottom = effectiveComposerHeight + pageBottom + 24.dp)) {
            if (state.hasEarlierMessages || state.loadingEarlierMessages) item(key = "earlier-messages") {
                Box(Modifier.fillMaxWidth().padding(bottom = 24.dp), contentAlignment = Alignment.Center) {
                    TextButton(onClick = { onAction(AiUiAction.LoadEarlierMessages) }, enabled = !state.loadingEarlierMessages) {
                        Text(if (state.loadingEarlierMessages) "正在加载更早的消息…" else "加载更早的消息")
                    }
                }
            }
            if (welcome) item(key = "empty-conversation") {
                AiChatWelcomeContent(suggestions, flight, { listState.firstVisibleItemScrollOffset },
                    enabled = !state.running && !state.uploadingImages && state.pendingPlan == null,
                    canFly = state.pendingImages.isEmpty()) { prompt ->
                    onAction(AiUiAction.Input(prompt))
                    onAction(AiUiAction.Send)
                }
            }
            itemsIndexed(rows, key = { _, message -> message.id }, contentType = { _, message -> message.role }) { index, message ->
                Box(Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null,placementSpec=musicMotion(240))
                    .padding(top = aiChatMessageGap(messages.getOrNull(index - 1), message).dp)) {
                CompositionLocalProvider(LocalMioMessage provides message.id) {
                    MioReplyEntrance(index == messages.size, state.progress) {
                        AiMessageCard(message,
                            progress = state.progress.takeIf { state.running && message.id == activeAssistant },
                            onPlayTrack = onPlayTrack, onOpenPlaylist = onOpenPlaylist,
                            streaming = state.running && message.id == streamingId,
                            animateCards = message.id !in shownCards, onCardsEntered = { shownCards.add(message.id) },
                            onPreviewImage = { previewImage = AiImagePreviewRequest(it) },
                            onTrialDraft = { onAction(AiUiAction.PreviewDraft(it)) })
                    }
                }
                }
            }
            if (!flying && state.running && state.generatingTurnId == null && activeAssistant == null) item(key = "pending") {
                Box(Modifier.padding(top = 16.dp)) { AiExecutionSection(state.progress ?: "正在准备回复") }
            }
            state.error?.takeUnless { flying }?.let { error -> item(key = "error") {
                MioEntrance("error-${messages.lastOrNull()?.id}-$error") {
                    Text(error, modifier = Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            } }
            item(key = "task-actions") {
                MioReveal(state.canContinue || state.canRetry || state.canUndo) {
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.canContinue) TextButton(onClick = { onAction(AiUiAction.ContinueTask) }, enabled = !state.running) { Text("继续任务") }
                    if (state.canRetry) TextButton(onClick = { onAction(AiUiAction.Retry) }, enabled = !state.running) { Text("重试") }
                    if (state.canUndo) TextButton(onClick = { onAction(AiUiAction.Undo) }, enabled = !state.running) { Text("撤销上次操作") }
                }
                }
            }
        }
        }.map { it.measure(constraints) }
        val tail = subcompose("tail") {
            MioReveal(!intent.following && listState.canScrollForward,resize=false) {
                FilledTonalButton(onClick = { intent.resumeFollow() }, modifier=Modifier.height(38.dp)) {
                    Icon(Icons.Rounded.ArrowDownward,null,Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("回到底部",style=MaterialTheme.typography.labelMedium)
                }
            }
        }.map { it.measure(loose) }
        // 同一帧里一起测量输入框和顶栏，列表上下留白直接用实测高度，避免首帧闪一下。
        layout(constraints.maxWidth, constraints.maxHeight) {
            chat.forEach { it.placeRelative(0, 0) }
            tail.forEach { it.placeRelative((constraints.maxWidth-it.width)/2,
                (constraints.maxHeight-(effectiveComposerHeight+pageBottom+8.dp).roundToPx()-it.height).coerceAtLeast(0),zIndex=2f) }
            toolbar.forEach { it.placeRelative(0, 0, zIndex = 2f) }
            // 列表仍绘制到播放条后方，仅输入框与末尾留白避让播放条，避免玻璃采到空白。
            val defaultHeightPx = with(density) { AiChatDefaultComposerHeight.roundToPx() }
            composer.forEach {
                val height = maxOf(it.height, defaultHeightPx)
                it.placeRelative(0, (constraints.maxHeight - height - pageBottom.roundToPx()).coerceAtLeast(0), zIndex = 1f)
            }
        }
    }
    AiImageLightbox(previewImage) { previewImage = null }
    }
    }
}

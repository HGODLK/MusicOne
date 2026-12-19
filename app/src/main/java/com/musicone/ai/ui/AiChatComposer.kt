package com.musicone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot

/** 输入框放在背景采样层外面，直接复用搜索框和播放条的实时毛玻璃效果。 */
@Composable
internal fun AiChatComposer(state: AiAssistantUiState, onAction: (AiUiAction) -> Unit,
    backdrop: GraphicsLayer, bounds: Rect, modifier: Modifier = Modifier,
    onPreviewImage: (String) -> Unit = {}) {
    val occlusion = LocalAiComposerBackdrop.current
    DisposableEffect(occlusion) { onDispose { occlusion?.bounds = Rect.Zero } }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AI_MAX_PICK_IMAGES),
    ) { uris ->
        if (uris.isNotEmpty()) onAction(AiUiAction.PickImages(uris.map { it.toString() }))
    }
    var input by rememberSaveable(state.currentConversationId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(state.input, TextRange(state.input.length)))
    }
    val echoes = remember(state.currentConversationId) { AiInputEchoes() }
    LaunchedEffect(state.input) {
        // 文本没变时不动 TextFieldValue（保留光标和输入法候选状态），只有外部真的改了内容才替换。
        val echo = echoes.consume(state.input)
        if (!echo && state.input != input.text) input = TextFieldValue(state.input, TextRange(state.input.length))
    }
    val motion = remember { MainSourceSearchMotion() }
    val density = LocalDensity.current
    LaunchedEffect(Unit) {
        if (ExperiencePreferences.options.reduceMotion) motion.menu.snapTo(1f)
        else motion.menu.animateTo(1f, PlayerEnterAnimation)
    }
    BoxWithConstraints(modifier.fillMaxWidth().onGloballyPositioned { occlusion?.bounds = it.boundsInRoot() }) {
    val viewport = maxWidth
    val lightSurface = MaterialTheme.colorScheme.background.luminance() >= .3f
    MusicOneBackdropGlass(backdrop, bounds, Modifier.fillMaxWidth(), RoundedCornerShape(28.dp),
        blurRadius = 28.dp,
        containerColor = if (lightSurface) Color.White.copy(alpha = .28f) else Color(0xFF242526).copy(alpha = .82f),
        fallbackColor = if (lightSurface) Color(0xFFF6F7F8) else Color(0xFF242526),
        border = androidx.compose.foundation.BorderStroke(1.dp,
            if (lightSurface) Color(0xFFE0E2E6) else Color.White.copy(alpha = .16f)), visualOffset = {
            // 沿用搜索输入的开合进度、曲线与从右侧进入的定位函数，只移动合成后的玻璃。
            val open = motion.menu.value
            val frame = MainSourceSearchGeometry(viewport * open, 0.dp, 0.dp, 0.dp, 28.dp, viewport, 0.dp)
            Offset(with(density) { searchContentOffset(viewport, frame, open).toPx() }, 0f)
        }) {
        // 把高度动画放在毛玻璃里面，这样外层玻璃和列表底部留白能同步拿到变化中的高度。
        Column(Modifier.animateContentSize(animationSpec = musicMotion(220))
            .padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 8.dp)) {
            state.visionNotice?.let { notice ->
                AiVisionNoticeBar(
                    notice = notice,
                    showSettings = !state.currentVisionEnabled,
                    onOpenSettings = { onAction(AiUiAction.ShowConfig) },
                    onDismiss = { onAction(AiUiAction.DismissVisionNotice) },
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            AiPendingImageStrip(
                images = state.pendingImages,
                uploading = state.uploadingImages,
                onRemove = { onAction(AiUiAction.RemovePendingImage(it)) },
                onPreview = onPreviewImage,
                modifier = Modifier.padding(end = 12.dp),
            )
            BasicTextField(input, {
                val textChanged = input.text != it.text
                input = it
                if (textChanged) { echoes.sent(it.text); onAction(AiUiAction.Input(it.text)) }
            },
                Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 160.dp)
                    .padding(end = 12.dp).semantics { contentDescription = "发消息" },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), maxLines = 5,
                enabled = !motion.menu.isRunning && motion.menu.value == 1f,
                decorationBox = { field -> Box {
                    MioReveal(input.text.isEmpty(),resize=false) { Text("发消息", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    field()
                } })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val canPick = motion.menu.value == 1f && !state.running && !state.uploadingImages
                    IconButton(
                        onClick = {
                            if (state.pendingImages.size >= AI_MAX_PICK_IMAGES) onAction(AiUiAction.PickImages(listOf("")))
                            else imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        },
                        enabled = canPick,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            Icons.Rounded.AddPhotoAlternate,
                            contentDescription = "选择图片或视频",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    MioReveal(state.pendingImages.isNotEmpty()) {
                        Text("${state.pendingImages.size}/$AI_MAX_PICK_IMAGES",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val canSend = state.running || (!state.uploadingImages && (state.input.isNotBlank() || state.pendingImages.isNotEmpty()))
                FilledIconButton(onClick = { onAction(if (state.running) AiUiAction.Stop else AiUiAction.Send) },
                    enabled = motion.menu.value == 1f && canSend, modifier = Modifier.size(48.dp)) {
                    AnimatedContent(state.running,transitionSpec={ mioEnter() togetherWith mioExit() },label="发送状态") { running ->
                        Icon(if (running) Icons.Rounded.Stop else Icons.AutoMirrored.Rounded.Send,
                            contentDescription = if (running) "停止生成" else "发送消息")
                    }
                }
            }
        }
    }
    }
}

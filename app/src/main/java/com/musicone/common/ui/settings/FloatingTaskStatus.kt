package com.musicone

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** 固定在底部安全区上方的任务进度与瞬态提示，字体与播放器导入共用。[onCancel] 为空时不显示取消按钮。 */
@Composable
internal fun FloatingTaskStatus(
    backdrop: GraphicsLayer,
    hostBounds: Rect,
    bottomInset: Dp,
    task: CustomFontActiveTask?,
    notice: CustomFontNotice?,
    onCancel: (() -> Unit)?,
    onNoticeEnd: (CustomFontNotice) -> Unit,
    modifier: Modifier = Modifier,
    errorMillis: Long = 3_500L,
) {
    if (task == null && notice == null) return
    Box(
        modifier = modifier.fillMaxWidth().navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = bottomInset + 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (task != null) {
            MusicOneBackdropGlass(
                backdropLayer = backdrop,
                backdropBounds = hostBounds,
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                containerColor = playlistMenuContainer,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(task.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (task.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (onCancel != null) LibraryActionButton("取消当前任务", onCancel, primary = false)
                }
            }
        } else if (notice != null) {
            val alpha = remember { Animatable(1f) }
            LaunchedEffect(notice.id) {
                alpha.snapTo(1f)
                delay(if (notice.isError) errorMillis else 1_800L)
                alpha.animateTo(0f, musicMotion(300))
                onNoticeEnd(notice)
            }
            MusicOneBackdropGlass(
                backdropLayer = backdrop,
                backdropBounds = hostBounds,
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().graphicsLayer { this.alpha = alpha.value },
                shape = RoundedCornerShape(20.dp),
                containerColor = playlistMenuContainer,
            ) {
                Box(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Text(
                        notice.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (notice.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

package com.musicone

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun aiUserBubbleMaxWidth(readingWidth: Dp): Dp = minOf(600.dp, readingWidth * .88f)

/** 欢迎页灵感气泡和正式用户气泡共用同一套宽度、字号和内边距，飞过去交接时换行不会跳。 */
@Composable
internal fun AiUserBubble(
    text: String,
    maximumWidth: Dp,
    modifier: Modifier = Modifier,
    suggestion: Float = 0f,
    images: List<String> = emptyList(),
    onPreviewImage: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(22.dp, (6f + 16f * suggestion).dp, 22.dp, 22.dp),
        color = lerp(colors.primaryContainer, lerp(colors.surface, colors.primaryContainer, .64f), suggestion),
        modifier = modifier.widthIn(max = maximumWidth)) {
        if (images.isEmpty()) {
            // 只收窄气泡两侧的留白，正文始终按最终宽度测量。
            Text(text, Modifier.layout { measurable, constraints ->
                val child = measurable.measure(constraints)
                val extra = minOf((8.dp.toPx() * suggestion).toInt(), constraints.maxWidth - child.width)
                layout(child.width + extra, child.height) { child.placeRelative(extra / 2, 0) }
            }.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onPrimaryContainer)
        } else {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AiBubbleImageGrid(images, maximumWidth, onPreviewImage)
                if (text.isNotBlank()) {
                    Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
        }
    }
}

package com.musicone

import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.util.Calendar
import kotlin.math.sin

/** 请求立即发出。列表保留欢迎项直到气泡落位，避免首条消息再次从底部入场。 */
internal class MioWelcomeFlight {
    var selected by mutableIntStateOf(-1)
        private set
    var flying by mutableStateOf(false)
        private set
    val clock = Animatable(0f)
    var duration = 0
        private set

    var sliding by mutableStateOf(false)
        private set

    fun slideOut() {
        duration = 260
        sliding = true
        flying = true
    }

    fun begin(index: Int, distanceDp: Float) {
        duration = (420 + distanceDp * .18f).toInt().coerceIn(420, 550)
        selected = index
        flying = true
    }

    suspend fun reset() {
        clock.snapTo(0f)
        selected = -1
        sliding = false
    }

    suspend fun run() {
        clock.snapTo(0f)
        clock.animateTo(duration.toFloat(), tween(duration, easing = LinearEasing))
        flying = false
    }
}

private fun Modifier.welcomeExit(flight: MioWelcomeFlight, delay: Int) = graphicsLayer {
    // 旧图层释放前仍可能被绘制，落位后保持退出终态。
    if (flight.sliding) return@graphicsLayer
    val p = FastOutSlowInEasing.transform(
        ((flight.clock.value - delay) / 185f).coerceIn(0f, 1f))
    translationY = 16.dp.toPx() * p
    alpha = 1f - p
}

@Composable
internal fun AiChatWelcomeContent(
    suggestions: List<AiWelcomeSuggestion>,
    flight: MioWelcomeFlight,
    scrollOffset: () -> Int,
    enabled: Boolean,
    canFly: Boolean,
    onSelectPrompt: (String) -> Unit,
) {
    val heading = remember { aiWelcomeHeading(Calendar.getInstance()) }
    val density = LocalDensity.current.density
    val reduce = ExperiencePreferences.options.reduceMotion
    var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var top by remember { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned {
        root = it
        top = it.positionInRoot().y
    }) {
        val maximum = aiUserBubbleMaxWidth(maxWidth)
        // 外框固定测量，整列滑出时不把自身位移反馈给下一帧的终点。
        Column(Modifier.fillMaxWidth().graphicsLayer {
            if (flight.sliding) {
                val p = FastOutSlowInEasing.transform((flight.clock.value / flight.duration).coerceIn(0f, 1f))
                translationY = -(top + size.height).coerceAtLeast(0f) * p
            }
        }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).welcomeExit(flight, 0),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(heading.title, style = MaterialTheme.typography.headlineSmall)
                Text(heading.subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("试试这样问我：", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp))
            }
            suggestions.forEachIndexed { index, suggestion ->
                var delta by remember { mutableStateOf(Offset.Zero) }
                val chosen = flight.selected == index
                val ms = if (chosen) flight.clock.value else 0f
                val p = if (chosen) FastOutSlowInEasing.transform(
                    ((ms - 80f) / (flight.duration - 100f)).coerceIn(0f, 1f)) else 0f
                // 测量不参与变换的外框，宽度约束与正式消息一致，横屏滚动过的距离也计入落点。
                Box(Modifier.zIndex(if (chosen) 1f else 0f).onGloballyPositioned { child ->
                    val parent = root ?: return@onGloballyPositioned
                    if (!flight.sliding && parent.isAttached && child.isAttached) {
                        delta = Offset((parent.size.width - child.size.width).toFloat(), 0f) -
                            parent.localPositionOf(child, Offset.Zero)
                    }
                }) {
                    val transform = if (!chosen) Modifier.welcomeExit(flight, 25 * (index + 1))
                    else Modifier.graphicsLayer {
                        val y = delta.y + scrollOffset()
                        val arc = minOf(56.dp.toPx(), delta.x * .18f, kotlin.math.abs(y) * .24f)
                        translationX = delta.x * p
                        translationY = y * p - 4f * arc * p * (1f - p)
                        val press = sin(Math.PI * (ms / 160f).coerceIn(0f, 1f)).toFloat()
                        val settle = sin(Math.PI * ((ms - flight.duration + 100f) / 100f).coerceIn(0f, 1f)).toFloat()
                        scaleX = 1f - .04f * press + .012f * settle
                        scaleY = scaleX
                    }
                    AiUserBubble(suggestion.text, maximum, suggestion = 1f - p,
                        modifier = transform.clickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                            enabled = enabled && !flight.flying) {
                            if (flight.flying) return@clickable
                            if (canFly && !reduce) flight.begin(index, delta.getDistance() / density)
                            onSelectPrompt(suggestion.text)
                        })
                }
            }
        }
    }
}

package com.musicone.playerstyle
import com.musicone.playerpage.*

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.musicone.*
import com.musicone.sourceintegration.HostLyricsState
import com.musicone.sourceintegration.SourcePlayerLyricsController

/** 只有作者明确编排了入场位移才让位；字号、颜色、透明度变化不应取消原生上滑。 */
internal fun MscsElementExtras.nativeEntrance() = entrance == "native" || entrance != "none" && motions.none {
    (it.trigger == "shown" || it.trigger == "lyrics" || it.trigger == "!lyrics") &&
        (it.property == MscsProperty.X || it.property == MscsProperty.Y)
}

internal class MscsLyricWindow(val exit: Boolean, val preview: MscsPreview?, val retired: () -> Unit)
internal val LocalMscsLyricWindow = compositionLocalOf<MscsLyricWindow?> { null }

/** 同一页可以有多个歌词窗口，每个窗口独立预对齐，不能共用音源包的单例面板。 */
@Composable
internal fun MscsNativeLyrics(window: MscsLyricWindow, context: PlayerPageContext, modifier: Modifier, state: HostLyricsState,
    playback: PlayerPlayback) {
    val track = state.track ?: return
    val scope = rememberCoroutineScope()
    val panel = remember { SourcePlayerLyricsController(scope) }
    val motion = panel.motion
    val tablet = context.form == PlayerPageForm.TABLET
    val style = if (context.form == PlayerPageForm.PHONE_PORTRAIT) PlayerLyricsStyle.STACKED else PlayerLyricsStyle.SIDE
    val shown by remember(context) { derivedStateOf { context.transition.interactive } }
    val hidden by remember(context) { derivedStateOf { context.transition.progress <= 0f } }
    val hand = window.preview?.takeIf { it.changesVisibility }
    val done by rememberUpdatedState(window.retired)
    val rise = remember { Animatable(0f) }
    val exitAlpha = remember { Animatable(1f) }
    val leaving = window.exit
    val router = LocalMscsEnvironment.current?.router
    val edge = if (tablet || router == null || leaving) Modifier else Modifier.pointerInput(router, motion) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            router.edge = motion.listEdge
        }
    }
    LaunchedEffect(shown, hidden, leaving, hand, style, tablet) {
        when {
            hidden -> {
                panel.request(false)
                motion.resetWhileHidden()
                rise.snapTo(0f)
                exitAlpha.snapTo(1f)
            }
            hand != null -> {
                panel.request(true)
                exitAlpha.snapTo(1f)
                if (!tablet && !motion.dragging) motion.beginDrag()
                snapshotFlow { hand.presence }.collect { fraction ->
                    if (tablet) rise.snapTo(fraction) else motion.dragTo(fraction)
                }
            }
            leaving && (tablet || style == PlayerLyricsStyle.SIDE) -> {
                // 横屏或平板离场时在可见窗口内同步淡出并轻柔下移，避免被外层拉高列表挡住显得“钉住后突灭”。
                panel.request(false)
                exitAlpha.animateTo(0f, musicMotion(220))
            }
            shown || leaving -> {
                val open = !leaving
                panel.request(open)
                if (open) exitAlpha.snapTo(1f)
                if (tablet) rise.animateTo(if (open) 1f else 0f, musicMotion(360))
                else if (motion.dragging) motion.resetWhileHidden(open)
                else if (style == PlayerLyricsStyle.SIDE) motion.moveLandscape(open, motion.dragTravelPx)
                else motion.moveTo(open, prepareOpening = open && (state.loadState != LyricLoadState.LOADING || !track.lyrics.isNullOrEmpty()))
            }
        }
        if (leaving) done()
    }
    Box(modifier.clipToBounds().graphicsLayer {
        if (exitAlpha.value < 1f) {
            alpha = exitAlpha.value
            translationY = (1f - exitAlpha.value) * 28.dp.toPx()
        }
    }.then(edge)) {
        if (tablet) {
            CompositionLocalProvider(LocalPlayerVisible provides shown) {
                PlayerSyncedLyricsContent(track, state.loadState, playback, Modifier.fillMaxSize().graphicsLayer {
                    translationY = size.height * (1f - rise.value)
                }, active = shown, followPlayback = shown && hand == null && !leaving,
                    prepareWhileHidden = !shown, trackTransitionDirection = state.direction)
            }
        } else panel.Panel(style, Modifier.fillMaxSize(), track, state.loadState, playback, shown,
            state.direction, localWindow = true)
    }
}

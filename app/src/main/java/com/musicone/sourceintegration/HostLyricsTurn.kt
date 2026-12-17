package com.musicone.sourceintegration

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import com.musicone.ExperiencePreferences
import com.musicone.musicMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import com.musicone.PhonePlayerTurn

private const val LYRICS_TURN_CAPTURE_MILLIS = 160L
/** 换方向后页面迟迟没有转起来（例如这次布局没有变化），就不再等，直接淡出旧画面。 */
private const val LYRICS_TURN_START_MILLIS = 400L

internal val LocalHostLyricsTurn = staticCompositionLocalOf<HostLyricsTurn?> { null }

/** 歌词在外层整块转屏时，由外层告诉里面它登记的键。 */
internal val LocalHostLyricsTurnKey = staticCompositionLocalOf<String?> { null }

/** 歌词跟着哪一组转屏弹簧走。 */
internal class HostLyricsTurnMotion(val turn: PhonePlayerTurn, val key: String)

/** 一块歌词区域的旧画面；pivot 是当时正在唱的那句在区域里的位置。 */
@Stable
internal class HostLyricsFrame {
    var request by mutableStateOf<CompletableDeferred<Unit>?>(null)
    var image by mutableStateOf<ImageBitmap?>(null)
    var imagePivot = Offset.Zero
    val alpha = Animatable(0f)
    var motion: HostLyricsTurnMotion? = null
    /** 为真时旧画面的浓淡跟着转屏弹簧走；还没转起来以前一直盖着。 */
    var following by mutableStateOf(false)
    var layer: GraphicsLayer? = null
    var pivot: (Size) -> Offset = { Offset(0f, .5f) }

    /** 旧画面此刻还剩多浓；弹簧走到哪，新旧歌词就换到哪。 */
    fun cover(): Float = when {
        image == null -> 0f
        following -> 1f - (motion?.let { it.turn.drawingProgress(it.key) } ?: 1f)
        else -> alpha.value
    }

    fun pivotPx(size: Size): Offset = pivot(size).let { Offset(it.x * size.width, it.y * size.height) }
}

/** 数据播放器转屏时的歌词交接：旧排版随歌词一起飞行并淡出，盖住新排版换行和归位的过程。 */
@Stable
internal class HostLyricsTurn(private val scope: CoroutineScope) {
    private val frames = LinkedHashSet<HostLyricsFrame>()
    private var fading: Job? = null

    fun attach(frame: HostLyricsFrame) { frames += frame }
    fun detach(frame: HostLyricsFrame) { frames -= frame }

    suspend fun rotate(allowed: () -> Boolean, change: () -> Unit) {
        if (frames.isEmpty() || ExperiencePreferences.options.reduceMotion) { change(); return }
        val captured = frames.associateWith { capture(it) }
        if (!allowed()) return
        // 从盖上旧画面到安排淡出必须一气做完，中途被新的转向取消也不能把旧画面留在屏幕上。
        withContext(NonCancellable) {
            fading?.cancel()
            captured.forEach { (frame, shot) ->
                // 取图失败就直接换排版，不因此耽误转屏。
                frame.following = false
                frame.alpha.snapTo(if (shot == null) 0f else 1f)
                frame.image = shot?.first
                if (shot != null) frame.imagePivot = shot.second
            }
            val before = captured.keys.associateWith { it.motion?.turn?.generation }
            change()
            fadeOut(before)
        }
    }

    /** 新排版换行、归位都发生在弹簧刚起步时，那时旧画面还几乎完全盖着；途中再反向会先重新截下眼前的画面。 */
    private fun fadeOut(targets: Map<HostLyricsFrame, Int?>) {
        fading = scope.launch {
            supervisorScope {
                targets.map { (frame, generation) ->
                    launch {
                        val turn = frame.motion?.turn
                        val started = turn != null && withTimeoutOrNull(LYRICS_TURN_START_MILLIS) {
                            snapshotFlow { turn.generation != generation && turn.isTurning }.first { it }
                        } == true
                        if (started) {
                            frame.following = true
                            snapshotFlow { !turn!!.isTurning || frame.cover() <= .002f }.first { it }
                        } else frame.alpha.animateTo(0f, musicMotion(240))
                        frame.image = null
                        frame.following = false
                    }
                }.joinAll()
            }
        }
    }

    private suspend fun capture(frame: HostLyricsFrame): Pair<ImageBitmap, Offset>? {
        val layer = frame.layer ?: return null
        val request = CompletableDeferred<Unit>()
        frame.request = request
        return try {
            withTimeoutOrNull(LYRICS_TURN_CAPTURE_MILLIS) {
                request.await()
                val pivot = frame.pivotPx(Size(layer.size.width.toFloat(), layer.size.height.toFloat()))
                layer.toImageBitmap() to pivot
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
        finally { if (frame.request === request) frame.request = null }
    }
}

/** 没有转屏交接时只是普通容器，音源自建页的歌词不受影响。 */
@Composable
internal fun HostLyricsTurnFrame(pivot: (Size) -> Offset, motion: HostLyricsTurnMotion? = null, content: @Composable () -> Unit) {
    val turn = LocalHostLyricsTurn.current
    if (turn == null) { content(); return }
    val layer = rememberGraphicsLayer()
    val frame = remember { HostLyricsFrame() }
    SideEffect { frame.pivot = pivot; frame.motion = motion }
    DisposableEffect(turn, frame, layer) {
        frame.layer = layer
        turn.attach(frame)
        onDispose { turn.detach(frame); frame.layer = null }
    }
    Box(Modifier.fillMaxSize().drawWithContent {
        fun blended() {
            drawContent()
            // 新旧两版以正在唱的那句对齐。
            frame.image?.let { drawImage(it, frame.pivotPx(size) - frame.imagePivot, alpha = frame.cover()) }
        }
        val request = frame.request
        if (request != null && !request.isCompleted) {
            layer.record { blended() }
            drawLayer(layer)
            request.complete(Unit)
        } else blended()
    }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            alpha = 1f - frame.cover()
        }) { content() }
    }
}

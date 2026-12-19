package com.musicone.playerstyle.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.musicone.*
import com.musicone.playerpage.*
import com.musicone.playerstyle.*
import com.musicone.source.sdk.SourceLyricTiming
import com.musicone.sourceintegration.SourcePlayerDataCache
import com.musicone.sourceintegration.sourcePlayerTimeline
import kotlinx.coroutines.delay

internal class PreviewRecording {
    var actions: LivePreviewActions? = null
}

/** 只有预览自己的时钟、队列和状态可以被手势或录制指令改变。 */
internal class LivePreviewActions(val playback: PreviewPlayback, val motion: PageMotion, private val work: PreviewWork) :
    PlayerPageActions, PlayerDismissGestureActions, PlayerSeekPreviewActions {
    private val cache = SourcePlayerDataCache()
    var height = work.device.heightPx.toFloat()
    var favorite by mutableStateOf(false)
    var queue by mutableStateOf(false)
    var track by mutableStateOf(work.song.track)
    var direction by mutableStateOf(TrackTransitionDirection.NEXT)
    var loadState by mutableStateOf(work.song.lyrics)
    var timeline by mutableStateOf(sourcePlayerTimeline(playback.state.value,playback.playbackProgress.value,playback.playbackActivity.value))
    val lyrics by derivedStateOf { if (track.id == work.song.track.id) work.lyrics else cache.lyrics(track,loadState) { SourceLyricTiming() } }
    val transition get() = PlayerPageTransition(motion.value,motion.wantsOpen,motion.phase == MotionPhase.SHOWN,ExperiencePreferences.options.reduceMotion)
    fun close() { if (queue) queue = false else motion.request(false) }
    fun tick() {
        playback.advance()
        val state = playback.state.value
        track = state.currentTrack ?: work.song.track
        direction = state.trackTransitionDirection
        loadState = state.lyricLoadState
        timeline = sourcePlayerTimeline(state,playback.playbackProgress.value,playback.playbackActivity.value)
    }
    override fun togglePlay() {
        val state = playback.state.value
        playback.state.value = state.copy(isPlaying = !state.isPlaying)
        tick()
    }
    override fun next() = playback.step(true)
    override fun previous() = playback.step(false)
    override fun seekTo(trackId: String, generation: Long, positionMs: Long) {
        if (playback.playbackProgress.value.generation == generation)
            playback.seekToForTrack(trackId,positionMs.toFloat()/track.durationMs.coerceAtLeast(1))
    }
    override fun previewSeek(trackId: String, generation: Long, positionMs: Long?) {
        if (positionMs == null) playback.seekPreview.clear()
        else playback.seekPreview.update(positionMs.toFloat()/track.durationMs.coerceAtLeast(1),track.durationMs)
    }
    override fun cyclePlaybackMode() {
        val state = playback.state.value
        playback.state.value = when {
            state.shuffle -> state.copy(shuffle=false,repeatMode=RepeatMode.ONE)
            state.repeatMode == RepeatMode.ONE -> state.copy(repeatMode=RepeatMode.ALL)
            else -> state.copy(shuffle=true)
        }
    }
    override fun toggleFavorite() { favorite = !favorite }
    override fun openQueue() { queue = true }
    override fun selectQuality(id: String) = Unit
    override fun refreshQualities() = Unit
    override fun retryLyrics() = Unit
    override fun dismissDragStart() = motion.beginDrag()
    override fun dismissDrag(deltaPx: Float) { motion.dragTo(motion.value-deltaPx/height.coerceAtLeast(1f)) }
    override fun dismissDragEnd(velocityPxPerSecond: Float) {
        motion.request(motion.value - velocityPxPerSecond*.15f/height.coerceAtLeast(1f) > .75f)
    }
    override fun dismissDragCancel() = motion.request(true)
}

@Composable
internal fun LivePreview(work: PreviewWork, controller: PreviewRecording, onDismiss: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val playback = remember(work) { PreviewPlayback(work.song,work.shot.playing,scope,live=true) }
    val motion = remember(work) { PageMotion(scope,false,480,360).apply { waitForTarget = false } }
    val actions = remember(work) { LivePreviewActions(playback,motion,work) }
    val context = remember(work) { PreviewContext(work,playback,false,actions) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(actions) {
        controller.actions = actions
        motion.onHidden = { latestDismiss() }
        onDispose { controller.actions = null; motion.onHidden = {} }
    }
    LaunchedEffect(actions) {
        motion.request(true)
        while (true) {
            actions.tick()
            delay(50)
        }
    }
    val state by playback.state.collectAsState()
    val preset = work.preset
    val cover = if (preset.usesCover) rememberMscsCoverPalette(actions.track) else emptyMap()
    val active = preset.runtime.active(state.isPlaying,actions.favorite,work.shot.dark,actions.lyrics.lines.isNotEmpty(),work.device.cutout != null)
    val scene = rememberMscsScene(preset,work.device.form,PREVIEW_STYLE_KEY,cover,active,work.shot.dark) ?: return
    MscsAssetWarmup(scene,preset.pack,work.device.form)
    Box(Modifier.fillMaxSize().onSizeChanged { actions.height = it.height.toFloat() }.graphicsLayer {
        val fraction = motion.value.coerceIn(0f,1f)
        alpha = fraction
        translationY = (1f-fraction)*size.height
    }) {
        MscsRenderer(preset.pack,scene,context,motion,playback,overlayOpen=actions.queue)
        if (actions.queue) {
            Box(Modifier.fillMaxSize().clickable { actions.queue=false })
            LazyColumn(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.6f)
                .background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
                items(state.queue) { item ->
                    Text(item.title, Modifier.fillMaxWidth().clickable { playback.playTrack(item); actions.queue=false }.padding(18.dp),
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

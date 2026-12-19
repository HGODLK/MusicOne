package com.musicone.playerstyle

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource

@Composable
internal fun MscsVideo(ref: String?, fit: MscsFit, env: MscsEnvironment, modifier: Modifier) {
    val data = ref?.let { env.assets.bytes(it) }
    Box(modifier.clipToBounds()) {
        if (data == null) return@Box
        val visible by remember(env) { derivedStateOf { env.visible } }
        val playing by remember(env) { derivedStateOf { env.shown } }
        if (visible) MscsVideoLayer(data, fit, env.assets.posters, playing)
    }
}

@Composable
internal fun MscsVideoLayer(data: ByteArray, fit: MscsFit, posters: MscsVideoPosters, playing: Boolean) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    key(data, posters) {
        val poster by produceState(posters.cached(data)) { value = posters.load(data) }
        var ready by remember { mutableStateOf(false) }
        var started by remember { mutableStateOf(false) }
        // 展开只画首帧，收起保留已显示的纹理，拖动取消时继续原来的进度。
        if (lifecycle.isAtLeast(Lifecycle.State.STARTED) && (playing || started)) {
            AndroidView(
                factory = { context -> MscsVideoView(context, data) { ready = it } },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.dispose() },
                update = { it.update(fit, playing) }
            )
            SideEffect { started = true }
        }
        if (!ready) poster?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = fit.scale()) }
    }
}

internal fun videoScale(fit: MscsFit, videoAspect: Float, boxAspect: Float): Pair<Float, Float> {
    val ratio = videoAspect / boxAspect
    return when (fit) {
        MscsFit.COVER -> maxOf(1f, ratio) to maxOf(1f, 1f / ratio)
        MscsFit.CONTAIN -> minOf(1f, ratio) to minOf(1f, 1f / ratio)
        MscsFit.FILL -> 1f to 1f
    }
}

/** 纹理参与父层的裁切、旋转和透明度合成。收到实际纹理更新才撤下首帧。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MscsVideoView(context: Context, private val bytes: ByteArray, private val ready: (Boolean) -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener, Player.Listener {
    private var surface: Surface? = null
    private var player: ExoPlayer? = null
    private var fit = MscsFit.COVER
    private var aspect = 0f
    private var playing = false
    private var shown = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun update(mode: MscsFit, play: Boolean) {
        if (fit != mode) {
            fit = mode
            resize()
        }
        playing = play
        player?.playWhenReady = play
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val output = Surface(texture)
        surface = output
        val source = ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(bytes) })
            .createMediaSource(MediaItem.fromUri("memory:///loop"))
        val video = ExoPlayer.Builder(context.applicationContext).build()
        player = video
        video.addListener(this)
        video.trackSelectionParameters = video.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        video.volume = 0f
        video.repeatMode = Player.REPEAT_MODE_ONE
        video.setVideoSurface(output)
        video.setMediaSource(source)
        video.playWhenReady = playing
        video.prepare()
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.width <= 0 || videoSize.height <= 0) return
        aspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
        resize()
    }

    private fun resize() {
        if (width <= 0 || height <= 0 || aspect <= 0f) return
        val scale = videoScale(fit, aspect, width.toFloat() / height)
        setTransform(Matrix().apply { setScale(scale.first, scale.second, width / 2f, height / 2f) })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = resize()

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (!shown && player != null) {
            shown = true
            ready(true)
        }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        dispose()
        return true
    }

    override fun onPlayerError(error: PlaybackException) = dispose()

    fun dispose() {
        player?.removeListener(this)
        player?.release()
        player = null
        surface?.release()
        surface = null
        shown = false
        ready(false)
    }
}

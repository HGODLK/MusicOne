package com.musicone.playerstyle.preview

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.musicone.CompactPlayerLayoutSpec
import com.musicone.LocalPhonePlayerPresentation
import com.musicone.LocalPhonePlayerRotation
import com.musicone.LocalPlayerAtmosphereMotion
import com.musicone.LocalPlayerLayoutSpec
import com.musicone.LocalPlayerQueueState
import com.musicone.LocalPlayerVisible
import com.musicone.MusicOneColors
import com.musicone.MusicOneDarkColors
import com.musicone.MusicOneTheme
import com.musicone.PageMotion
import com.musicone.PlayerPlayback
import com.musicone.PlayerSyncedLyricsContent
import com.musicone.TrackTransitionDirection
import com.musicone.playerpage.PlayerAudioLevels
import com.musicone.playerpage.PlayerBackdropAccess
import com.musicone.playerpage.PlayerClock
import com.musicone.playerpage.PlayerClockAccess
import com.musicone.playerpage.PlayerLyrics
import com.musicone.playerpage.PlayerLyricsDataAccess
import com.musicone.playerpage.PlayerPageActions
import com.musicone.playerpage.PlayerPageComponentsAccess
import com.musicone.playerpage.PlayerPageContext
import com.musicone.playerpage.PlayerPageSettingsAccess
import com.musicone.playerpage.PlayerPageTransition
import com.musicone.playerpage.PlayerSharedElement
import com.musicone.playerpage.PlayerTilt
import com.musicone.playerstyle.LocalMscsFixedHost
import com.musicone.playerstyle.LocalMscsLyricWindow
import com.musicone.playerstyle.MSCS_AUTOMIX_FLAGS
import com.musicone.playerstyle.MscsAssetWarmup
import com.musicone.playerstyle.MscsFixedHost
import com.musicone.playerstyle.MscsNativeLyrics
import com.musicone.playerstyle.MscsRenderer
import com.musicone.playerstyle.PreparedPreset
import com.musicone.playerstyle.hasSettings
import com.musicone.playerstyle.rememberMscsCoverPalette
import com.musicone.playerstyle.rememberMscsScene
import com.musicone.rememberPlayerAtmosphereMotionState
import com.musicone.rememberPlayerQueueState
import com.musicone.sourceintegration.HostLyricsState
import com.musicone.sourceintegration.HostPlayerClockFace
import com.musicone.sourceintegration.HostPlayerComponents
import com.musicone.sourceintegration.SourcePlayerBackdropContent
import com.musicone.sourceintegration.rememberHostPlayerTime
import com.musicone.sourceintegration.sourcePlayerTimeline
import kotlin.math.abs
import kotlin.math.sin

/** 一张图渲染所需的全部内容，进入界面之前已经在后台备好。 */
internal class PreviewWork(val shot: PlayerShot, val device: PreviewDevice, val preset: PreparedPreset, val song: PreviewSong, val lyrics: PlayerLyrics, val recording: PreviewRecording? = null)

/** 音频数据固定在中等响度，频谱有高有低，能看出柱子怎么排。 */
private object StillAudio : PlayerAudioLevels {
    override val level = .55f
    override val bass = .7f
    override val mid = .5f
    override val treble = .4f
    override val bandCount = 32
    override fun band(index: Int) = .25f + .6f * abs(sin(index * .7f))
}

private object StillTilt : PlayerTilt { override val x = 0f; override val y = 0f }

/** 把草稿按真页面的渲染入口画出来；播放、设置、状态和设备数据都是给定的，碰不到真播放器。 */
@Composable
internal fun PreviewPage(work: PreviewWork, onComposed: () -> Unit) {
    val device = work.device
    val system = LocalConfiguration.current
    val config = remember(device, work.shot.dark, system) { Configuration(system).apply {
        screenWidthDp = device.width.toInt(); screenHeightDp = device.height.toInt(); smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
        orientation = if (device.width > device.height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or
            if (work.shot.dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    } }
    CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(device.density, LocalDensity.current.fontScale)) {
        MusicOneTheme {
            // 应用设成“始终深色”时也按要求的深浅画。
            MaterialTheme(colorScheme = if (work.shot.dark) MusicOneDarkColors else MusicOneColors) {
                val previewAutoMix = work.shot.states.any { it in MSCS_AUTOMIX_FLAGS }
                CompositionLocalProvider(
                    LocalPhonePlayerRotation provides device.rotation, LocalPhonePlayerPresentation provides null,
                    LocalPlayerQueueState provides rememberPlayerQueueState(), LocalPlayerAtmosphereMotion provides rememberPlayerAtmosphereMotionState(),
                    LocalPlayerLayoutSpec provides CompactPlayerLayoutSpec, LocalPlayerVisible provides true,
                    LocalMscsFixedHost provides remember(device, previewAutoMix) {
                        MscsFixedHost(device.cornerDp, device.cutout, StillAudio, StillTilt, if (previewAutoMix) .5f else 0f)
                    },
                ) {
                    Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(device.width.dp, device.height.dp).clipToBounds()) {
                        if (work.recording == null) PreviewScene(work, onComposed)
                        else {
                            LivePreview(work, work.recording)
                            SideEffect(onComposed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewScene(work: PreviewWork, onComposed: () -> Unit) {
    val scope = rememberCoroutineScope()
    val playback = remember(work) { PreviewPlayback(work.song, work.shot.playing, scope) }
    val preset = work.preset
    val cover = if (preset.usesCover) rememberMscsCoverPalette(work.song.track) else emptyMap()
    val favorite = "favorite" in work.shot.states
    val previewAutoMix = buildSet {
        work.shot.states.filterTo(this) { it in MSCS_AUTOMIX_FLAGS }
        if (isNotEmpty()) add("automix")
    }
    val active = preset.runtime.active(work.shot.playing, favorite, work.shot.dark, work.lyrics.lines.isNotEmpty(),
        work.device.cutout != null, autoMix = previewAutoMix)
    val scene = rememberMscsScene(preset, work.device.form, PREVIEW_STYLE_KEY, cover, active, work.shot.dark) ?: return
    MscsAssetWarmup(scene, preset.pack, work.device.form)
    val context = remember(work, playback) { PreviewContext(work, playback, favorite) }
    val motion = remember(scope) { PageMotion(scope, true, 480, 360) }
    MscsRenderer(preset.pack, scene, context, motion, playback, overlayOpen = false)
    SideEffect(onComposed)
}

/** 设置项按这个键读取；没有人写过它，读到的总是清单里的默认值。 */
internal const val PREVIEW_STYLE_KEY = "preview"

private object NoActions : PlayerPageActions {
    override fun togglePlay() = Unit
    override fun next() = Unit
    override fun previous() = Unit
    override fun seekTo(trackId: String, generation: Long, positionMs: Long) = Unit
    override fun cyclePlaybackMode() = Unit
    override fun selectQuality(id: String) = Unit
    override fun refreshQualities() = Unit
    override fun openQueue() = Unit
    override fun toggleFavorite() = Unit
    override fun retryLyrics() = Unit
}

internal class PreviewContext(private val work: PreviewWork, private val playback: PlayerPlayback, private val initialFavorite: Boolean,
    private val live: LivePreviewActions? = null) :
    PlayerPageContext, PlayerLyricsDataAccess, PlayerBackdropAccess, PlayerPageComponentsAccess, PlayerPageSettingsAccess, PlayerClockAccess {
    override val components = HostPlayerComponents(this, playback)
    override val favorite get() = live?.favorite ?: initialFavorite
    override val lyricsData get() = live?.lyrics ?: work.lyrics
    override val hasSettings = work.preset.pack.manifest.hasSettings()
    override val timeline get() = live?.timeline ?: sourcePlayerTimeline(playback.state.value, playback.playbackProgress.value, playback.playbackActivity.value)
    override val form = work.device.pageForm
    override val safeDrawingInsets = work.device.insets
    override val transition get() = live?.transition ?: PlayerPageTransition(1f, opening = true, interactive = true, reduceMotion = false)
    override val actions: PlayerPageActions = live ?: NoActions
    override fun openSettings() = Unit
    override fun dismiss() { live?.close() }
    override fun onFailure(message: String) = Unit

    @Composable override fun rememberClock(smooth: Boolean): PlayerClock = rememberHostPlayerTime(visible = true, smooth = false)
    @Composable override fun Clock(modifier: Modifier, color: Color?) = HostPlayerClockFace(true, live?.track ?: work.song.track, color, modifier)
    @Composable override fun Backdrop(modifier: Modifier) =
        SourcePlayerBackdropContent(live?.track ?: work.song.track, true, { live?.direction ?: TrackTransitionDirection.NEXT }, modifier)

    @Composable override fun Lyrics(modifier: Modifier) {
        val state = HostLyricsState(live?.track ?: work.song.track, live?.loadState ?: work.song.lyrics, live?.direction ?: TrackTransitionDirection.NEXT)
        val window = LocalMscsLyricWindow.current
        if (window != null) MscsNativeLyrics(window, this, modifier, state, playback)
        else PlayerSyncedLyricsContent(live?.track ?: work.song.track, live?.loadState ?: work.song.lyrics, playback, modifier, active = true, followPlayback = true,
            trackTransitionDirection = state.direction)
    }

    @Composable override fun SharedElement(element: PlayerSharedElement, modifier: Modifier, content: @Composable () -> Unit) =
        Box(modifier, propagateMinConstraints = true) { content() }
}

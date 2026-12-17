package com.musicone.playerstyle.preview

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.*
import com.musicone.playerpage.PlayerLyrics
import com.musicone.playerstyle.*
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.draftForms
import com.musicone.playerstyle.draft.playerFormDisplayName
import com.musicone.source.sdk.SourceLyricTiming
import com.musicone.sourceintegration.SourcePlayerDataCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class DraftTrialLoaded(
    val title: String,
    val preset: PreparedPreset,
    val form: String,
    val formNote: String?,
    val song: PreviewSong,
    val lyrics: PlayerLyrics,
)

/**
 * 临时全屏交互式试用播放器草稿：可实际点击与划动歌词/按钮，不影响当前选用的播放器和任何偏好设置。
 */
@Composable
internal fun PlayerDraftTrialOverlay(
    draftId: String?,
    playbackState: MusicOneUiState? = null,
    onDismiss: () -> Unit,
) {
    if (draftId == null) return
    val context = LocalContext.current.applicationContext
    val configuration = LocalConfiguration.current
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    val currentForm = remember(configuration) {
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isPhonePlayerConfiguration(configuration)) if (landscape) "phoneLandscape" else "phonePortrait"
        else if (landscape) "tabletLandscape" else "tabletPortrait"
    }
    var loaded by remember(draftId, currentForm) { mutableStateOf<DraftTrialLoaded?>(null) }
    var error by remember(draftId, currentForm) { mutableStateOf<String?>(null) }

    LaunchedEffect(draftId, currentForm) {
        loaded = null
        error = null
        try {
            val result = withContext(Dispatchers.IO) {
                val workspace = PlayerWorkspace.get(context)
                val draft = workspace.load(draftId) ?: throw IllegalArgumentException("找不到这份草稿")
                val check = checkDraft(workspace.pack(draft))
                val ready = check.pack ?: throw IllegalArgumentException("草稿还有 ${check.errors.size} 处错误，修复通过后再试玩")
                val forms = draftForms(ready.manifest)
                val matched = when {
                    currentForm in forms -> currentForm
                    currentForm == "phoneLandscapeReverse" && "phoneLandscape" in forms -> "phoneLandscape"
                    else -> forms.firstOrNull() ?: throw IllegalArgumentException("草稿缺少可用布局形态")
                }
                val formNote = if (matched == currentForm) null
                else "未适配当前形态，已按「${playerFormDisplayName(matched)}」布局预览"
                val song = currentSong(playbackState) ?: sampleSong()
                val cover = song.track.artworkUrl?.let { runCatching { ArtworkRepository.load(it) }.getOrNull() }
                ArtworkColorFieldRepository.prepare(song.track.artworkIdentity(), cover)
                val lyrics = SourcePlayerDataCache().lyrics(
                    song.track,
                    song.lyrics.takeIf { it == LyricLoadState.READY } ?: LyricLoadState.UNAVAILABLE,
                ) { SourceLyricTiming() }
                val preset = PreparedPreset(ready) { pack ->
                    createMscsRuntime(context, pack, PREVIEW_STYLE_KEY,
                        MscsPageState(parseMscsStateDefinitions(pack.manifest), null, { null }, {}))
                }
                DraftTrialLoaded(draft.title.ifBlank { draft.id }, preset, matched, formNote, song, lyrics)
            }
            loaded = result
        } catch (failure: Exception) {
            error = failure.message ?: "无法加载草稿预览"
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = onDismiss)
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val current = loaded
            when {
                error != null -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(error.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                    Button(onClick = onDismiss) { Text("关闭") }
                }
                current == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> DraftTrialScene(current, dark, onDismiss)
            }
            Row(
                Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(shape = CircleShape, color = Color.Black.copy(alpha = .55f)) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "退出试玩预览", tint = Color.White)
                    }
                }
                loaded?.let { info ->
                    Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = .55f)) {
                        Text(
                            info.formNote ?: "试玩预览 · ${info.title}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DraftTrialScene(loaded: DraftTrialLoaded, dark: Boolean, onDismiss: () -> Unit) {
    val hostContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val work = remember(loaded, dark, hostContext) {
        PreviewWork(
            shot = PlayerShot(loaded.form, emptySet(), playing = true, dark = dark),
            device = previewDevice(hostContext, loaded.form),
            preset = loaded.preset,
            song = loaded.song,
            lyrics = loaded.lyrics,
        )
    }
    val playback = remember(work) { PreviewPlayback(work.song, playing = true, scope = scope) }
    val cover = if (loaded.preset.usesCover) rememberMscsCoverPalette(work.song.track) else emptyMap()
    val active = loaded.preset.runtime.active(true, false, dark, work.lyrics.lines.isNotEmpty(), work.device.cutout != null)
    val scene = rememberMscsScene(loaded.preset, loaded.form, PREVIEW_STYLE_KEY, cover, active, dark) ?: return
    MscsAssetWarmup(scene, loaded.preset.pack, loaded.form)
    val context = remember(work, playback) { TrialPreviewContext(work, playback, onDismiss) }
    val motion = remember(scope) { PageMotion(scope, true, 480, 360) }
    CompositionLocalProvider(
        LocalPlayerQueueState provides rememberPlayerQueueState(),
        LocalPlayerAtmosphereMotion provides rememberPlayerAtmosphereMotionState(),
        LocalPlayerLayoutSpec provides CompactPlayerLayoutSpec,
        LocalPlayerVisible provides true,
    ) {
        MscsRenderer(loaded.preset.pack, scene, context, motion, playback, overlayOpen = false)
    }
}

/** 复用 PreviewPage 的隔离上下文，并把返回动作接到退出试玩浮层。 */
private class TrialPreviewContext(
    work: PreviewWork,
    playback: PlayerPlayback,
    private val onDismiss: () -> Unit,
) : com.musicone.playerpage.PlayerPageContext,
    com.musicone.playerpage.PlayerLyricsDataAccess,
    com.musicone.playerpage.PlayerBackdropAccess,
    com.musicone.playerpage.PlayerPageComponentsAccess,
    com.musicone.playerpage.PlayerPageSettingsAccess,
    com.musicone.playerpage.PlayerClockAccess {
    private val delegate = PreviewContext(work, playback, favorite = false)
    override val form get() = delegate.form
    override val safeDrawingInsets get() = delegate.safeDrawingInsets
    override val transition get() = delegate.transition
    override val actions get() = delegate.actions
    override val timeline get() = delegate.timeline
    override val favorite get() = delegate.favorite
    override fun dismiss() = onDismiss()
    override fun onFailure(message: String) = Unit
    override val lyricsData get() = delegate.lyricsData
    override val components get() = delegate.components
    override val hasSettings get() = false
    override fun openSettings() = Unit
    @Composable override fun Backdrop(modifier: Modifier) = delegate.Backdrop(modifier)
    @Composable override fun Lyrics(modifier: Modifier) = delegate.Lyrics(modifier)
    @Composable override fun SharedElement(element: com.musicone.playerpage.PlayerSharedElement, modifier: Modifier, content: @Composable () -> Unit) =
        delegate.SharedElement(element, modifier, content)
    @Composable override fun rememberClock(smooth: Boolean) = delegate.rememberClock(smooth)
    @Composable override fun Clock(modifier: Modifier, color: Color?) = delegate.Clock(modifier, color)
}

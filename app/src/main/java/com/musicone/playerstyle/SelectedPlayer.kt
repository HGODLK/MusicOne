package com.musicone.playerstyle

import com.musicone.playerpage.PlayerPageOpening
import com.musicone.playerpage.PlayerSharedElement
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.*
import com.musicone.source.sdk.*
import com.musicone.sourceintegration.SourcePlayerUiBridge
import com.musicone.sourceintegration.collectPlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.MaterialTheme
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect

private data class SelectedPlaybackState(val track: MusicTrack?, val playing: Boolean, val lyricLoadState: LyricLoadState)

@Composable
internal fun rememberSelectedPlayer(playback: MusicPlaybackRuntime, presentation: PhonePlayerPresentation,
    mainId: String): SourcePlayerUiBridge? {
    val config = LocalConfiguration.current
    val slot = playerSlot(isPhonePlayerConfiguration(config), config.orientation == Configuration.ORIENTATION_LANDSCAPE)
    val styles = rememberPlayerStyles()
    val key = PlayerChoices.selected(slot).ifBlank { PlayerChoices.selected("global") }
    val style = resolvePlayer(styles, key, mainId, slot).style ?: return null
    // 这个函数由应用根页面调用，这里只能读很少变化的值；随歌曲和播放变化的部分都在 SelectedPlayerScene 里。
    val hasTrack by playback.collectPlaybackState { it.currentTrack != null }
    if (!hasTrack) return null
    val layout = rememberUpdatedState(when {
        slot != "phone" -> slot
        presentation.customRotation == 0 || "phoneLandscape" !in style.forms -> "phonePortrait"
        presentation.customRotation < 0 -> "phoneLandscapeReverse"
        else -> "phoneLandscape"
    })
    // 不把手机方向或曲目放入实例键，避免旋转、切歌时丢失歌词与手势状态。
    return key(style.key, style.instance, style.revision) {
        var failed by remember { mutableStateOf(false) }
        val load = style.load
        val android = LocalContext.current.applicationContext
        val prepared = if (load == null) null else produceState<PreparedPreset?>(null) {
            try { value = withContext(Dispatchers.Default) { PreparedPreset(load()) { createMscsRuntime(android, it, style.key) } } }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                // 切回经典之前先说明原因，不让用户以为是自己点错了。
                Toast.makeText(android, error.message?.takeIf { it.isNotBlank() } ?: "播放器读取失败，已改用经典播放页", Toast.LENGTH_LONG).show()
                failed = true
            }
        }.value
        val pack = prepared?.pack
        val scene = remember { mutableStateOf<MscsScene?>(null) }
        if (prepared != null) SelectedPlayerScene(prepared, playback, style.key, layout, scene)
        val ready by remember { derivedStateOf { scene.value != null } }
        if (failed || pack == null || !ready) null else remember(playback, pack) {
            SourcePlayerUiBridge(style, playback, pack, layout, scene) { failed = true }
        }
    }
}

/** 歌曲、播放状态、取色变化都在这里消化，只有算出来的场景真的变了才通知页面。 */
@Composable
private fun SelectedPlayerScene(prepared: PreparedPreset, playback: MusicPlaybackRuntime, styleKey: String,
    layout: State<String>, scene: MutableState<MscsScene?>) {
    val state by playback.collectPlaybackState { SelectedPlaybackState(it.currentTrack, it.isPlaying, it.lyricLoadState) }
    val track = state.track ?: return
    val lyricLoadState = state.lyricLoadState
    val visualTrack by rememberPlayerVisualTrack(track, playback.rapidTrackSwitch, playback.state)
    val coverTrack = if (prepared.usesCover && prepared.usesAutoMixColor) autoMixArtworkTrack(visualTrack) else visualTrack
    val cover = if (prepared.usesCover) rememberMscsCoverPalette(coverTrack) else emptyMap()
    val favorite = visualTrack.id in LocalMusicFavorites.current.state.ids
    val dark = MaterialTheme.colorScheme.background.luminance() < .5f
    prepared.runtime.takeIf { "seeking" in it.mentioned }?.let { runtime ->
        LaunchedEffect(runtime, playback) { playback.seekPreview.position.collect { runtime.seeking = it != null } }
    }
    prepared.runtime.takeIf { "volumeChanging" in it.mentioned }?.let { runtime ->
        LaunchedEffect(runtime, playback) { playback.mediaVolume.dragging.collect { runtime.volumeChanging = it } }
    }
    prepared.runtime.takeIf { runtime -> runtime.mentioned.any { it in MSCS_AUTOMIX_FLAGS } }?.let { runtime ->
        LaunchedEffect(runtime) { AutoMixSession.active.collect { runtime.autoMixFlags = mscsAutoMixFlags(it) } }
    }
    // 切歌等待歌词加载的短暂空窗保留上次稳定值，防止状态反复跳变触发整页重排。
    var stableSynced by remember { mutableStateOf(!track.lyrics.isNullOrEmpty()) }
    val previewLyrics = playback.rapidTrackSwitch.presentation.collectAsStateWithLifecycle().value
    val synced = when {
        previewLyrics != null -> if (previewLyrics.lyricsResolved) previewLyrics.lyricsAvailable else stableSynced
        lyricLoadState == LyricLoadState.LOADING && track.lyrics.isNullOrEmpty() -> stableSynced
        else -> (!track.lyrics.isNullOrEmpty()).also { stableSynced = it }
    }
    val active = prepared.runtime.active(state.playing, favorite, dark, synced)
    val next = rememberMscsScene(prepared, layout.value, styleKey, cover, active, dark)
    scene.value = next
    if (next != null) MscsAssetWarmup(next, prepared.pack, layout.value)
}

/** 仅当前方案在后台按形态展开布局，旋转时不重新读取或校验图片。 */
internal class PreparedPreset(val pack: MscsPackage, createRuntime: (MscsPackage) -> MscsRuntime) {
    val usesCover = mscsUsesCover(pack)
    val usesAutoMixColor = mscsUsesAutoMixColor(pack)
    val runtime = createRuntime(pack)
    val images = MscsRenderImageCache()
    private val layouts = MSCS_LAYOUT_FORMS.mapNotNull { form -> mscsLayoutOrNull(pack, form)?.let { form to it } }.toMap()

    fun layout(form: String): JSONObject? = mscsLayoutForms(form).firstNotNullOfOrNull(layouts::get)
}

/** 字体在这里落盘并载入，页面第一次出现就是正确的字体。 */
internal fun createMscsRuntime(context: Context, pack: MscsPackage, styleKey: String,
    page: MscsPageState = createMscsPageState(pack, styleKey, mscsPreferences(context))): MscsRuntime {
    val assets = MscsAssets(pack.assets, mscsUserImageDirectory(context, styleKey), File(context.cacheDir, "mscs_fonts"))
    assets.prepareFonts()
    val audio = pack.manifest.optString("capability") == "croissant" &&
        pack.manifest.optJSONObject("runtime")?.optBoolean("audio") == true
    val frames = pack.manifest.optJSONObject("runtime")?.let { it.optString("mode") == "logic" && it.optBoolean("frames") } == true
    val forms = MSCS_LAYOUT_FORMS.mapNotNull { form ->
        mscsLayoutOrNull(pack, form)?.let { layout ->
            val signals = mscsBoundSignals(layout).toMutableSet()
            if (audio) signals.add("@audio.level")
            if (frames) { signals.add("@time.elapsed"); signals.add("@progress.smooth") }
            form to signals
        }
    }.toMap()
    return MscsRuntime(assets, page, forms.values.flatten().toSet(), mscsMentionedStates(pack),
        mscsProgram(pack)?.let { source ->
            val api = if (pack.manifest.optJSONObject("runtime")?.opt("settings") == true)
                ScriptSettings(styleKey, parseMscsSettings(pack.manifest)) else null
            val runtime = pack.manifest.getJSONObject("runtime")
            ScriptProgram(source, styleKey, api, runtime.optBoolean("lyricStage"), runtime.optBoolean("lyrics"), runtime.optString("mode") == "logic", runtime.optInt("apiVersion") == 2, frames)
        }, forms)
}

private fun mscsLayoutOrNull(pack: MscsPackage, form: String): JSONObject? =
    if (!pack.manifest.getJSONObject("layouts").has(form)) null else mscsLayout(pack, form)

/** layout 标识当前用的是哪一份布局；backgroundSlots 含此刻隐藏的背景层。 */
internal class MscsScene(val background: MscsBackgroundSpec?, val elements: List<MscsRenderElement>,
    val contentColor: Color? = null, val backgrounds: List<MscsBackgroundSpec> = listOfNotNull(background),
    val backgroundSlots: Int = 1, val layout: Any? = null, val active: Set<String> = emptySet(),
    val runtime: MscsRuntime? = null, val baseColor: Color = Color.Black, val drag: MscsDragSpec? = null,
    /** 背景图缓存，由选中的播放器持有，提前解好供页面直接用。 */
    val images: MscsRenderImageCache = MscsRenderImageCache(),
    val automixColor: Boolean = false, val retainOnClose: Boolean = false,
    /** 布局级闲置触发，已按设置解析好时长。 */
    val idleActions: List<MscsIdleAction> = emptyList(), val form: String = "", val coverValues: Map<String, Any> = emptyMap()) {
    private val shared = elements.mapNotNullTo(mutableSetOf()) { it.shared }
    /** 飞入途中的圆角与静止时一致；圆形由飞行层按封面实际大小收到半径。 */
    private val artworkCorner = elements.firstOrNull { it.shared == PlayerSharedElement.ARTWORK }?.spec?.style
        ?.let { if (it.circle) MSCS_STYLE_NUMBERS.getValue("corner").endInclusive.toFloat() else it.corner } ?: 16f
    val opening = PlayerPageOpening(480, true, shared, pageFade = false, sharedOnClose = true,
        artworkCornerDp = artworkCorner, glass = true, barCrossfade = true)
}

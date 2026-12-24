package com.musicone

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import com.musicone.source.sdk.SourceArtworkKind
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Bitmap.shortSide get() = minOf(width, height)

internal fun playerCoverTarget(visible: Boolean, current: Boolean, pixels: Int, cachedSide: Int): Int? =
    pixels.takeIf { visible && current && it > cachedSide && it > 0 }

/** 按实际封面槽位升级清晰度，保留同一封面身份和已显示的预览帧。 */
@Composable
internal fun SizedPlayerCover(track: MusicTrack, preview: PlayerArtworkFrame, modifier: Modifier,
    content: @Composable (PlayerArtworkFrame, Modifier) -> Unit) {
    val context = LocalContext.current.applicationContext
    val visible = LocalPlayerVisible.current
    var pixels by remember { mutableIntStateOf(0) }
    val measured = modifier.onSizeChanged { pixels = maxOf(it.width, it.height) }
    val identity = track.artworkIdentity()
    var upgraded by remember(identity, track.source, visible) { mutableStateOf<PlayerArtworkFrame?>(null) }
    val bitmap = preview.bitmap
    val current = preview.identity == identity
    LaunchedEffect(identity, track.source, visible, pixels, current, bitmap) {
        val url = identity.url ?: return@LaunchedEffect
        if (!url.startsWith("http", true)) return@LaunchedEffect
        val cachedSide = maxOf(upgraded?.bitmap?.shortSide ?: 0, bitmap?.shortSide ?: 0)
        val side = playerCoverTarget(visible, current, pixels, cachedSide) ?: return@LaunchedEffect
        // 连续改变尺寸时由新布局取消旧请求，不逐帧下载过渡尺寸。
        withFrameNanos { }
        val large = withContext(Dispatchers.IO) {
            val resolved = ArtworkSizing.resolve(context, track.source.id, SourceArtworkKind.TRACK, url, null, side)
            if (resolved == url && side <= ArtworkRepository.MAX_ARTWORK_SIDE) null
            else ArtworkRepository.load(resolved, maxSide = side)
        } ?: return@LaunchedEffect
        if (large.shortSide > cachedSide) {
            upgraded = PlayerArtworkFrame(identity, large)
        }
    }
    val sharper = upgraded?.takeIf { current && (it.bitmap?.shortSide ?: 0) > (bitmap?.shortSide ?: 0) }
    content(sharper ?: preview, measured)
}

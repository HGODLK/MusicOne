package com.musicone

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.TextUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 给歌手小头像单独留一块小缓存，避免被大封面挤掉后每次开菜单都要重解码。 */
internal object ArtistAvatarCache {
    private val images = object : LruCache<String, Bitmap>(2 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = (value.byteCount / 1024).coerceAtLeast(1)
    }
    fun peek(url: String?): Bitmap? = url?.let {
        images.get(it) ?: ArtworkRepository.peek(it, 192) ?: ArtworkRepository.peek(it)
    }
    fun clear() = images.evictAll()
    /** 诊断用：头像缓存当前占用字节数。 */
    fun memoryCacheBytes(): Long = images.size().toLong() * 1024L
    suspend fun load(url: String?): Bitmap? {
        if (url.isNullOrBlank()) return null
        return peek(url) ?: ArtworkRepository.load(url, maxSide = 192)?.also { images.put(url, it) }
    }
}

/** 来源行、详情页和飞行层共用同一份头像和过渡进度。 */
internal class ArtistAvatarPresentation(initialUrl: String?, private val search: Boolean = false) {
    // 搜索列表原有的底色和淡入时长随头像一起交接，飞行中不换占位图。
    val startColor = if (search) 0xFF7BAA9B else 0xFFCEDCD7
    val endColor = if (search) 0xFF374A43 else 0xFF779187
    var url by mutableStateOf(initialUrl); private set
    var bitmap by mutableStateOf(if (search) ArtworkRepository.peek(url) else ArtistAvatarCache.peek(url)); private set
    val imageAlpha = Animatable(if (bitmap != null) 1f else 0f)
    val placeholderAlpha = Animatable(if (search && bitmap == null) 1f else 0f)
    private val loading = Mutex()

    // 菜单头像还没就绪就进入详情时，在原对象上补地址，飞行层和详情页沿用同一份淡入进度。
    fun supplyDetailUrl(detailUrl: String?) {
        if (bitmap == null && !detailUrl.isNullOrBlank() && detailUrl != url) url = detailUrl
    }

    suspend fun prepare(cached: (suspend () -> Bitmap?)? = null) = loading.withLock {
        if (bitmap != null && imageAlpha.value == 1f) return@withLock
        if (search) {
            val loaded = bitmap ?: (if (cached != null) cached() else ArtworkRepository.load(url)) ?: return@withLock
            bitmap = loaded
            imageAlpha.animateTo(1f, musicMotion(360))
            placeholderAlpha.snapTo(0f)
            return@withLock
        }
        val loaded = bitmap ?: ArtistAvatarCache.load(url)
        if (loaded != null) bitmap = loaded
        coroutineScope {
            launch { imageAlpha.animateTo(if (loaded != null) 1f else 0f, musicMotion(280)) }
            placeholderAlpha.animateTo(if (loaded == null) 1f else 0f, musicMotion(280))
        }
    }
}

@Composable
internal fun rememberArtistAvatar(url: String?, search: Boolean = false): ArtistAvatarPresentation {
    val avatar = remember(url, search) { ArtistAvatarPresentation(url, search) }
    val policy = LocalArtworkEntrancePolicy.current
    if (!search || policy.loadingAllowed) PrepareArtistAvatar(avatar, search && policy.cacheOnly)
    return avatar
}

@Composable
internal fun PrepareArtistAvatar(avatar: ArtistAvatarPresentation, cacheOnly: Boolean = false) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(avatar, avatar.url, cacheOnly) {
        if (avatar.bitmap != null && avatar.imageAlpha.value == 1f) return@LaunchedEffect
        withContext(Dispatchers.IO) { MusicDiskCache.get(context) }
        if (cacheOnly) avatar.prepare { ArtworkRepository.cached(avatar.url, context) }
        else avatar.prepare()
    }
}

@Composable
internal fun ArtistAvatar(avatar: ArtistAvatarPresentation, mark: String, modifier: Modifier, markSize: TextUnit) {
    Box(modifier.clip(CircleShape)) {
        Artwork(avatar.startColor, avatar.endColor, mark,
            Modifier.fillMaxSize().graphicsLayer { alpha = avatar.placeholderAlpha.value },
            markSize, Alignment.Center, CircleShape)
        avatar.bitmap?.let { bitmap ->
            Image(bitmap.asImageBitmap(), null,
                Modifier.fillMaxSize().graphicsLayer { alpha = avatar.imageAlpha.value },
                contentScale = ContentScale.Crop)
        }
    }
}

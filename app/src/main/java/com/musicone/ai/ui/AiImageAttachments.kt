package com.musicone

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musicone.playerstyle.draft.PlayerWorkspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 缩略图与原图比例内存缓存，避免列表滑动、输入法升降或点开大图首帧时重复解码闪烁。 */
private val aiThumbnailCache = object : LruCache<String, ImageBitmap>(48) {}
private val aiLatestThumbnailById = object : LruCache<String, ImageBitmap>(48) {}
private val aiImageAspectCache = object : LruCache<String, Float>(128) {}

internal fun cachedAiWorkspaceThumbnail(imageId: String): ImageBitmap? = aiLatestThumbnailById.get(imageId)

internal fun cachedAiWorkspaceAspect(imageId: String): Float? = aiImageAspectCache.get(imageId)

@Composable
internal fun rememberAiWorkspaceImageAspect(imageId: String): Float? {
    val context = LocalContext.current.applicationContext
    val cached = remember(imageId) { aiImageAspectCache.get(imageId) }
    val loaded by produceState(cached, imageId) {
        if (value != null) return@produceState
        val aspect = withContext(Dispatchers.IO) { readAiWorkspaceImageAspect(context, imageId) }
        if (aspect != null) aiImageAspectCache.put(imageId, aspect)
        value = aspect
    }
    return loaded
}

internal fun readAiWorkspaceImageAspect(context: Context, imageId: String): Float? {
    val file = PlayerWorkspace.get(context).imageFile(imageId) ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    return bounds.outWidth.toFloat() / bounds.outHeight.toFloat()
}

@Composable
internal fun rememberAiWorkspaceBitmap(imageId: String, maxSidePx: Int): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val cacheKey = "$imageId@$maxSidePx"
    val cached = remember(cacheKey) { if (maxSidePx <= 960) aiThumbnailCache.get(cacheKey) else null }
    val loaded by produceState(cached, imageId, maxSidePx) {
        if (value != null) return@produceState
        val bitmap = withContext(Dispatchers.IO) { decodeAiWorkspaceBitmap(context, imageId, maxSidePx) }
        if (bitmap != null) {
            if (maxSidePx <= 960) aiThumbnailCache.put(cacheKey, bitmap)
            aiLatestThumbnailById.put(imageId, bitmap)
            if (bitmap.height > 0) aiImageAspectCache.put(imageId, bitmap.width.toFloat() / bitmap.height.toFloat())
        }
        value = bitmap
    }
    return loaded
}

internal fun decodeAiWorkspaceBitmap(context: Context, imageId: String, maxSidePx: Int): ImageBitmap? {
    val file = PlayerWorkspace.get(context).imageFile(imageId) ?: return null
    if (imageId.startsWith("u-") && !imageId.isMioVideo()) {
        return runCatching { PlayerWorkspace.get(context).original(imageId)?.mioBitmap(maxSidePx)?.asImageBitmap() }.getOrNull()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    aiImageAspectCache.put(imageId, bounds.outWidth.toFloat() / bounds.outHeight.toFloat())
    val sample = aiImageSampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    return bitmap.asImageBitmap()
}

/** 发送前待附带图片的缩略图横条，支持预览大图与单张移除。 */
@Composable
internal fun AiPendingImageStrip(
    images: List<String>,
    uploading: Boolean,
    onRemove: (String) -> Unit,
    onPreview: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty() && !uploading) return
    val previewDispatcher = LocalAiImagePreview.current
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        images.forEach { id ->
            var tileBounds by remember(id) { mutableStateOf<Rect?>(null) }
            Box(Modifier.size(64.dp)) {
                val bitmap = rememberAiWorkspaceBitmap(id, 320)
                Box(
                    Modifier.fillMaxSize()
                        .onGloballyPositioned { tileBounds = it.boundsInRoot() }
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .clickable {
                            if (previewDispatcher != null) previewDispatcher(AiImagePreviewRequest(id, tileBounds, 12f))
                            else onPreview(id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (bitmap != null) {
                        Image(bitmap, contentDescription = "待发送图片", contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize())
                        MioVideoBadge(id)
                    } else {
                        Icon(Icons.Rounded.BrokenImage, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
                Box(
                    Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp)
                        .clip(CircleShape).background(Color.Black.copy(alpha = .62f))
                        .clickable { onRemove(id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "移除图片", tint = Color.White,
                        modifier = Modifier.size(13.dp))
                }
            }
        }
        if (uploading) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/** 选图受限或空间不足时的轻量提示条；视觉关闭时提供一键跳转设置。 */
@Composable
internal fun AiVisionNoticeBar(
    notice: String,
    showSettings: Boolean,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(notice, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (showSettings) {
                TextButton(onClick = { onDismiss(); onOpenSettings() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Text("去设置")
                }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "关闭提示", modifier = Modifier.size(16.dp))
            }
        }
    }
}

/**
 * 聊天里的图片展示（用户气泡、助手贴图、草稿预览图共用）：
 * 按原图比例完整展示，常规全面屏手机截图不裁剪，仅极端长宽比才裁切。
 */
@Composable
internal fun AiBubbleImageGrid(
    images: List<String>,
    maximumWidth: Dp,
    onPreview: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (images.isEmpty()) return
    val contentMax = (maximumWidth - 4.dp).coerceAtLeast(120.dp)
    val screenMaxHeight = (windowHeightDp() * .58f).coerceIn(220.dp, 420.dp)
    if (images.size == 1) {
        val id = images.first()
        val aspect = rememberAiWorkspaceImageAspect(id)
        val (w, h) = aiPreviewBoxSizeDp(aspect, minOf(280.dp, contentMax).value, screenMaxHeight.value)
        AiBubbleImageTile(id, Modifier.size(w.dp, h.dp), 960, cornerRadiusDp = 14f, onPreview = onPreview)
        return
    }
    val columns = if (images.size == 2 || images.size == 4) 2 else 3
    val gap = 8.dp
    val maxColWidth = if (columns == 2) 172.dp else 116.dp
    val colWidth = minOf(maxColWidth, ((contentMax - gap * (columns - 1)) / columns).coerceAtLeast(64.dp))
    val maxTileHeight = minOf(if (columns == 2) 380.dp else 260.dp, screenMaxHeight)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        images.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Top) {
                row.forEach { id ->
                    val aspect = rememberAiWorkspaceImageAspect(id)
                    val tileHeight = aiGridTileHeightDp(aspect, colWidth.value, maxTileHeight.value)
                    AiBubbleImageTile(id, Modifier.size(colWidth, tileHeight.dp), 720, cornerRadiusDp = 14f, onPreview = onPreview)
                }
            }
        }
    }
}

@Composable
private fun AiBubbleImageTile(
    id: String,
    modifier: Modifier,
    maxSidePx: Int,
    cornerRadiusDp: Float,
    onPreview: (String) -> Unit,
) {
    val previewDispatcher = LocalAiImagePreview.current
    var tileBounds by remember(id) { mutableStateOf<Rect?>(null) }
    // 懒列表预组合以及长工具输出中的屏外项只占位，进入裁剪区域才解码。
    val visible by remember(id) { derivedStateOf { tileBounds?.isEmpty == false } }
    val bitmap = if (visible) key(id) { rememberAiWorkspaceBitmap(id, maxSidePx) } else null
    Box(
        modifier
            .onGloballyPositioned { tileBounds = it.boundsInRoot() }
            .clip(RoundedCornerShape(cornerRadiusDp.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable {
                if (previewDispatcher != null) previewDispatcher(AiImagePreviewRequest(id, tileBounds, cornerRadiusDp))
                else onPreview(id)
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap, contentDescription = "预览图片", contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize())
            MioVideoBadge(id)
        } else if (visible) {
            Icon(Icons.Rounded.BrokenImage, contentDescription = "图片不可用",
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        }
    }
}

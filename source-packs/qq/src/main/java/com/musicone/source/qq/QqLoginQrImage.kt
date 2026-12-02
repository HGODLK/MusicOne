package com.musicone.source.qq

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.musicone.source.qq.internal.decodeBase64Bytes

/**
 * 二维码纯白安静区底板：官方安卓扫码 PNG 紧贴四边无留白，
 * 必须强制包裹足量纯白 Quiet Zone 并采用邻近采样（FilterQuality.None），
 * 确保深浅色模式和高低 DPI 屏幕下均清晰锐利、易识别。
 */
@Composable
internal fun QqQrSurfaceFrame(
    modifier: Modifier = Modifier,
    quietZone: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    val lightMode = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = if (lightMode) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)) else null,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(quietZone),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
internal fun QrCodeImage(content: String, modifier: Modifier = Modifier) {
    val bitmap = remember(content) { createQrBitmap(content) }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "QQ 音乐登录二维码",
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.None,
    )
}

@Composable
internal fun QrBase64Image(content: String, modifier: Modifier = Modifier) {
    val bitmap = remember(content) { decodeSharpQrBitmap(content) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "QQ 音乐登录二维码",
            modifier = modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
        )
    }
}

private fun decodeSharpQrBitmap(content: String): Bitmap? {
    val bytes = decodeBase64Bytes(content.substringAfter("base64,", content))
    if (bytes.isEmpty()) return null
    val options = BitmapFactory.Options().apply {
        inScaled = false
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}

private fun createQrBitmap(content: String, side: Int = 512): Bitmap {
    val matrix = QRCodeWriter().encode(
        content,
        BarcodeFormat.QR_CODE,
        side,
        side,
        mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
    )
    val pixels = IntArray(side * side) { index ->
        if (matrix[index % side, index / side]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
}

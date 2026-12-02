package com.musicone.source.qq

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musicone.source.qq.internal.PlatformQrLoginStatus
import com.musicone.source.qq.internal.QqAndroidQrClient

/**
 * QQ 音乐官方安卓统一扫码卡片：
 * 固定 1:1 二维码槽位避免状态切换跳动，状态变化通过同位遮罩平滑呈现，
 * 支持手机竖屏、手机横屏（双栏）与平板形态。
 */
@Composable
internal fun QqLoginQrCard(
    state: QqLoginUiState,
    onRefresh: () -> Unit,
    reduceMotion: Boolean,
    compactLandscape: Boolean = false,
    maxQrSize: Dp = 228.dp,
) {
    val hintText = state.qrMessage?.takeIf(String::isNotBlank) ?: QqAndroidQrClient.DEFAULT_SCAN_MESSAGE
    val canTapRefresh = state.qrStatus == PlatformQrLoginStatus.EXPIRED || state.qrStatus == PlatformQrLoginStatus.FAILED
    val showDimmedQr = state.qrStatus == PlatformQrLoginStatus.WAITING_CONFIRM || canTapRefresh

    if (compactLandscape) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QqQrFixedSlot(
                state = state,
                showDimmedQr = showDimmedQr,
                canTapRefresh = canTapRefresh,
                onRefresh = onRefresh,
                reduceMotion = reduceMotion,
                maxSize = maxQrSize.coerceIn(160.dp, 204.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                QqQrGuidanceBlock(
                    status = state.qrStatus,
                    hintText = hintText,
                    centered = false,
                )
                QqQrRefreshAction(
                    status = state.qrStatus,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "扫码登录 QQ 音乐",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            QqQrFixedSlot(
                state = state,
                showDimmedQr = showDimmedQr,
                canTapRefresh = canTapRefresh,
                onRefresh = onRefresh,
                reduceMotion = reduceMotion,
                maxSize = maxQrSize,
            )
            QqQrGuidanceBlock(
                status = state.qrStatus,
                hintText = hintText,
                centered = true,
            )
            QqQrRefreshAction(
                status = state.qrStatus,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun QqQrFixedSlot(
    state: QqLoginUiState,
    showDimmedQr: Boolean,
    canTapRefresh: Boolean,
    onRefresh: () -> Unit,
    reduceMotion: Boolean,
    maxSize: Dp,
) {
    val hasBitmap = state.qrImageBase64.isNotBlank() || state.qrUrl.isNotBlank()
    val slotModifier = Modifier
        .widthIn(max = maxSize)
        .fillMaxWidth()
        .aspectRatio(1f)
        .clip(RoundedCornerShape(20.dp))
        .let { base ->
            if (canTapRefresh) {
                base.clickable(role = Role.Button, onClickLabel = "刷新登录二维码", onClick = onRefresh)
            } else base
        }

    Box(modifier = slotModifier, contentAlignment = Alignment.Center) {
        // 底层始终保留固定 1:1 纯白安静区底板，防止加载/过期时发生布局塌缩
        QqQrSurfaceFrame(
            modifier = Modifier.fillMaxSize(),
            quietZone = if (maxSize < 190.dp) 12.dp else 16.dp,
        ) {
            if (hasBitmap) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (showDimmedQr) 0.16f else 1f },
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.qrImageBase64.isNotBlank()) QrBase64Image(state.qrImageBase64)
                    else QrCodeImage(state.qrUrl)
                }
            }
        }

        // 上层同位状态遮罩，平滑衔接不销毁底框
        AnimatedContent(
            targetState = state.qrStatus,
            transitionSpec = {
                fadeIn(qqLoginMotion(reduceMotion, 220)) togetherWith fadeOut(qqLoginMotion(reduceMotion, 160))
            },
            label = "QQ二维码同位状态遮罩",
            modifier = Modifier.fillMaxSize(),
        ) { status ->
            when (status) {
                PlatformQrLoginStatus.LOADING -> Box(
                    modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            strokeWidth = 2.6.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text("正在生成二维码", fontSize = 12.sp, color = Color(0xFF4A5568))
                    }
                }
                PlatformQrLoginStatus.WAITING_CONFIRM -> Box(
                    modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.86f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "已扫码",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "已扫码，等待确认",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1A202C),
                        )
                    }
                }
                PlatformQrLoginStatus.EXPIRED, PlatformQrLoginStatus.FAILED -> Box(
                    modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.86f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新二维码",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = if (status == PlatformQrLoginStatus.EXPIRED) "二维码已过期" else "二维码暂不可用",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF1A202C),
                        )
                        Text(
                            text = "点击刷新",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                PlatformQrLoginStatus.WAITING_SCAN,
                PlatformQrLoginStatus.IDLE,
                PlatformQrLoginStatus.SUCCESS -> Unit
            }
        }
    }
}

@Composable
private fun QqQrGuidanceBlock(
    status: PlatformQrLoginStatus,
    hintText: String,
    centered: Boolean,
) {
    val textColor = when (status) {
        PlatformQrLoginStatus.FAILED -> MaterialTheme.colorScheme.error
        PlatformQrLoginStatus.WAITING_CONFIRM -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = hintText,
        color = textColor,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
    )
}

@Composable
private fun QqQrRefreshAction(
    status: PlatformQrLoginStatus,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = status == PlatformQrLoginStatus.LOADING
    OutlinedButton(
        onClick = onRefresh,
        enabled = !busy,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Text(
            text = when (status) {
                PlatformQrLoginStatus.LOADING -> "正在生成二维码"
                PlatformQrLoginStatus.EXPIRED, PlatformQrLoginStatus.FAILED -> "重新生成二维码"
                else -> "刷新二维码"
            },
        )
    }
}

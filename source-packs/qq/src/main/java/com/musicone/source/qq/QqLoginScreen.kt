package com.musicone.source.qq

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musicone.source.qq.internal.PlatformLoginMethod

/** 短信与官方安卓统一扫码共用同一卡片，自适应手机竖屏、手机横屏与平板形态。 */
@Composable
internal fun QqLoginScreen(state: QqLoginUiState, actions: QqLoginActions, reduceMotion: Boolean, expiryNote: String? = null) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.background))),
    ) {
        val compactLandscape = maxWidth >= 560.dp && maxHeight < 520.dp
        val cardMaxWidth = if (compactLandscape && state.loginMethod != PlatformLoginMethod.SMS) 660.dp else 480.dp
        val maxQrSize = if (compactLandscape) (maxHeight - 168.dp).coerceIn(160.dp, 204.dp) else 228.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = if (compactLandscape) 12.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 返回按钮由宿主页头统一提供，竖屏顶部留白对齐卡片位置，横屏收紧留白确保二维码完整露出
            Spacer(Modifier.height(if (compactLandscape) 12.dp else 40.dp))
            Surface(
                modifier = Modifier.widthIn(max = cardMaxWidth).fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.84f),
            ) {
                Column(
                    modifier = Modifier.padding(if (compactLandscape) 18.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compactLandscape) 14.dp else 18.dp),
                ) {
                    // 上次掉登录的原因，便于排查；重新登录成功后清除。
                    expiryNote?.let {
                        Text(
                            text = "上次登录失效：$it",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                    QqLoginMethodSelector(state.loginMethod, actions.onSelectLoginMethod, enabled = !state.working)
                    AnimatedContent(
                        targetState = state,
                        contentKey = { it.loginMethod == PlatformLoginMethod.SMS },
                        transitionSpec = {
                            ((fadeIn(qqLoginMotion(reduceMotion, 320)) + slideInHorizontally(qqLoginMotion(reduceMotion, 360)) { it / 16 }) togetherWith
                                (fadeOut(qqLoginMotion(reduceMotion, 220)) + slideOutHorizontally(qqLoginMotion(reduceMotion, 280)) { -it / 16 }))
                                .using(SizeTransform(sizeAnimationSpec = { _, _ -> qqLoginMotion(reduceMotion, 300) }))
                        },
                        label = "QQ登录方式衔接",
                    ) { displayed ->
                        if (displayed.loginMethod == PlatformLoginMethod.SMS) {
                            QqSmsLoginContent(displayed, actions)
                        } else {
                            QqQrLoginContent(
                                state = displayed,
                                onRefresh = actions.onStartQrLogin,
                                reduceMotion = reduceMotion,
                                compactLandscape = compactLandscape,
                                maxQrSize = maxQrSize,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(if (compactLandscape) 32.dp else 110.dp))
        }
    }
}

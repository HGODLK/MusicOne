package com.musicone.playerstyle

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import com.musicone.AutoMixSession
import com.musicone.AutoMixVisualDrive
import com.musicone.ExperiencePreferences
import com.musicone.PlayerFavoriteColor
import com.musicone.musicMotion
import com.musicone.sourceintegration.HostElementStyle

/**
 * 切歌换色与封面渐变同长；布局开启 automixColor 时在自然过渡期间改按 AutoMix 听感曲线平滑变色。
 * 返回状态而不是颜色：在绘制阶段读取，换色期间页面不重组。
 */
@Composable
internal fun rememberMscsColor(target: Color): State<Color> {
    if (!LocalMscsAutoMixColor.current) {
        return animateColorAsState(target, musicMotion(420), label = "数据播放器颜色")
    }
    val shown = remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        val from = shown.value
        if (from == target) return@LaunchedEffect
        val active = AutoMixSession.active.value
        if (active != null && !ExperiencePreferences.options.reduceMotion) {
            val drive = AutoMixVisualDrive(active, 0f)
            val completed = drive.follow { clock ->
                shown.value = lerp(from, target, drive.progress(clock))
            }
            if (completed || shown.value == target) {
                shown.value = target
                return@LaunchedEffect
            }
        }
        val current = shown.value
        if (ExperiencePreferences.options.reduceMotion) {
            shown.value = target
        } else {
            val anim = Animatable(0f)
            anim.animateTo(1f, musicMotion(420)) {
                shown.value = lerp(current, target, value)
            }
            shown.value = target
        }
    }
    return shown
}

/** 写了 states 的进度条：颜色随状态用宿主弹簧过渡，中途切换目标时从当前颜色续接；绘制阶段读取。 */
@Composable
internal fun rememberMscsProgressColor(target: Color, stateful: Boolean, timing: MscsTiming?): State<Color> =
    if (stateful) animateColorAsState(target, mscsTransition(timing), label = "数据播放器进度颜色")
    else rememberMscsColor(target)

/** 必须在组合里拿到颜色的少数地方用；会逐帧重组，能用 [rememberMscsColor] 或 [mscsColorFade] 的不要用它。 */
@Composable
internal fun animatedMscsColor(target: Color?): Color? {
    if (target == null) return null
    val color by rememberMscsColor(target)
    return color
}

/** 整个元素只有一种颜色的类型；换色时给图层套滤镜，不重新组合也不重录文字。 */
private val MSCS_ONE_COLOR = setOf("title", "artist", "time", "text", "audioInfo", "quality", "controls", "playPause",
    "previous", "next", "playMode", "queue", "menu", "settings", "favorite")

/** 元素唯一的颜色；带底板、彩色图案或字影的元素不止一种颜色，返回空。 */
internal fun mscsOnlyColor(type: String, style: HostElementStyle, extras: MscsElementExtras, ink: Color, favorite: Boolean): Color? = when {
    extras.preview != null -> null
    type == "shape" -> if (extras.gradient != null) null else style.background ?: style.color ?: ink
    type == "image" -> extras.tint.takeIf { extras.asset != MSCS_COVER_ASSET && style.background == null }
    type !in MSCS_ONE_COLOR || style.background != null || extras.shadow != null && type in MSCS_TEXT_TYPES -> null
    type == "favorite" && favorite -> style.activeColor ?: PlayerFavoriteColor.takeIf { extras.icons == null }
    extras.icons != null -> extras.tint
    else -> style.color ?: ink
}

/** 内容已经按目标颜色画好，这里在渐变途中改染成眼前的颜色；停稳后不套滤镜。 */
@Composable
internal fun Modifier.mscsColorFade(target: Color?, identity: Any? = null): Modifier {
    if (target == null) return this
    // 收藏前后是两种颜色，点一下应当立即变，不当成切歌换色慢慢过渡。
    val shown = key(identity) { rememberMscsColor(target) }
    return graphicsLayer {
        val color = shown.value
        if (color == target) return@graphicsLayer
        colorFilter = ColorFilter.tint(color.copy(alpha = 1f))
        alpha = if (target.alpha <= 0f) 1f else (color.alpha / target.alpha).coerceIn(0f, 1f)
    }
}

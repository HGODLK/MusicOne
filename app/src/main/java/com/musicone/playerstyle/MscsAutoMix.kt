package com.musicone.playerstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.AutoMixKind
import com.musicone.AutoMixSession
import com.musicone.AutoMixTransition
import com.musicone.AutoMixVisualDrive
import kotlin.math.PI
import kotlin.math.sin

/** 宿主开放给 MSCS 的自然过渡状态；清单未提及的不会参与订阅与重组。 */
internal val MSCS_AUTOMIX_FLAGS = listOf(
    "automix",
    "automix.beatMatch",
    "automix.drumCut",
    "automix.echoOut",
    "automix.fade",
)

/** 宿主开放给 MSCS bind 的自然过渡连续信号。 */
internal val MSCS_AUTOMIX_SOURCES = setOf("@automix.progress", "@automix.mix")

/** 当前布局是否让 @cover.* 颜色跟随自然过渡听感曲线平滑变色。 */
internal val LocalMscsAutoMixColor = staticCompositionLocalOf { false }

internal fun mscsAutoMixKindFlag(kind: AutoMixKind): String = when (kind) {
    AutoMixKind.BEAT_MATCH -> "automix.beatMatch"
    AutoMixKind.DRUM_CUT -> "automix.drumCut"
    AutoMixKind.ECHO_OUT -> "automix.echoOut"
    AutoMixKind.FADE -> "automix.fade"
}

/** 从当前活跃的自然过渡构造对应宿主状态集合；无过渡时为空集。 */
internal fun mscsAutoMixFlags(transition: AutoMixTransition?): Set<String> =
    if (transition == null) emptySet()
    else setOf("automix", mscsAutoMixKindFlag(transition.plan.kind))

/**
 * 拱形混合强度（0 → 1 → 0）：A 独奏为 0，交叠最深为 1，过渡结束自然归 0。
 * 适合直接绑定到发光、模糊、缩放或光环透明度，收尾不跳变。
 */
internal fun mscsAutoMixMix(progress: Float): Float =
    sin(progress.coerceIn(0f, 1f) * PI).toFloat().coerceIn(0f, 1f)

/** 布局或清单里是否声明了 automixColor；没声明时不提前订阅自然过渡目标曲目。 */
internal fun mscsUsesAutoMixColor(pack: MscsPackage): Boolean =
    pack.manifest.toString().contains("automixColor") ||
        pack.assets.any { (path, bytes) ->
            path.startsWith("layouts/") && bytes.decodeToString().contains("automixColor")
        }

/** 实时自然过渡信号读取器；图层阶段按需读取，不触发页面重组。 */
@Stable
internal class MscsAutoMixSignal(
    val progress: () -> Float,
    val mix: () -> Float,
) {
    companion object {
        val Zero = MscsAutoMixSignal({ 0f }, { 0f })
    }
}

/** 仅在布局声明了 @automix.* 且页面可见时按需订阅自然过渡时钟，平时零协程零帧开销。 */
@Composable
internal fun rememberMscsAutoMixSignal(enabled: Boolean, visible: Boolean): MscsAutoMixSignal {
    val fixed = LocalMscsFixedHost.current
    if (fixed != null) {
        return remember(fixed) {
            MscsAutoMixSignal({ fixed.autoMixProgress }, { mscsAutoMixMix(fixed.autoMixProgress) })
        }
    }
    if (!enabled || !visible) return MscsAutoMixSignal.Zero
    val transition by AutoMixSession.active.collectAsStateWithLifecycle()
    val progress = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(transition) {
        val active = transition
        if (active == null) {
            progress.floatValue = 0f
            return@LaunchedEffect
        }
        val drive = AutoMixVisualDrive(active, 0f)
        progress.floatValue = drive.progress(active.clockMs())
        drive.follow { clock ->
            progress.floatValue = drive.progress(clock)
        }
        if (AutoMixSession.active.value !== active) progress.floatValue = 0f
    }
    return remember(progress) {
        MscsAutoMixSignal({ progress.floatValue }, { mscsAutoMixMix(progress.floatValue) })
    }
}

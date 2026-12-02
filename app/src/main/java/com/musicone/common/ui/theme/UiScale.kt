package com.musicone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

/** 界面大小四档：按系数缩放整个应用的 dp 与 sp；中档跟随系统显示大小，不做干预。 */
internal enum class UiScale(val storedValue: String, val label: String, val factor: Float) {
    EXTRA_SMALL("extra_small", "很小", .85f),
    SMALL("small", "小", .92f),
    MEDIUM("medium", "中", 1f),
    LARGE("large", "大", 1.1f);

    companion object {
        fun fromStored(value: String?): UiScale = entries.firstOrNull { it.storedValue == value } ?: MEDIUM
    }
}

/**
 * 只放大缩小像素密度，字号换算仍交给系统密度（保留 Android 14 起的非线性字体缩放）。
 * 其余换算走 Density 的默认实现，自动按缩放后的密度计算。
 */
private class UiScaledDensity(val base: Density, val factor: Float) : Density {
    override val density: Float get() = base.density * factor
    override val fontScale: Float get() = base.fontScale
    override fun TextUnit.toDp(): Dp = with(base) { this@toDp.toDp() }
    override fun Dp.toSp(): TextUnit = with(base) { this@toSp.toSp() }
    override fun equals(other: Any?): Boolean =
        other is UiScaledDensity && other.base == base && other.factor == factor
    override fun hashCode(): Int = base.hashCode() * 31 + factor.hashCode()
}

/**
 * 按“界面大小”设置提供缩放后的密度。可重复嵌套：已缩放的环境只会按当前档位重算，不会叠乘。
 * Dialog、Popup、DropdownMenu 是独立窗口，Compose 会在里面按系统密度重新提供 LocalDensity，
 * 所以弹窗内容也要再套一层（AlertDialog 用 [UiScaledAlertDialog]）。
 */
@Composable
internal fun ProvideUiScale(content: @Composable () -> Unit) {
    val current = LocalDensity.current
    val base = (current as? UiScaledDensity)?.base ?: current
    val factor = ExperiencePreferences.options.uiScale.factor
    val scaled = remember(base, factor) { if (factor == 1f) base else UiScaledDensity(base, factor) }
    CompositionLocalProvider(LocalDensity provides scaled, content = content)
}

/** 窗口真实像素宽度；LocalConfiguration 的 dp 按系统密度计，不能再用缩放后的密度换算。 */
@Composable
internal fun windowWidthPx(): Float = LocalConfiguration.current.run { screenWidthDp * densityDpi / 160f }

/** 窗口高度，换算成当前（缩放后）密度下的 dp。 */
@Composable
internal fun windowHeightDp(): Dp {
    val heightPx = LocalConfiguration.current.run { screenHeightDp * densityDpi / 160f }
    return with(LocalDensity.current) { heightPx.toDp() }
}

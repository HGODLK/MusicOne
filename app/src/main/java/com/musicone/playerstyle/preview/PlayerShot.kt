package com.musicone.playerstyle.preview

import android.content.Context
import androidx.compose.ui.geometry.Rect
import com.musicone.MiniPlayerSurfaceCorner
import com.musicone.PlayerScreenCutout
import com.musicone.isPhonePlayerConfiguration
import com.musicone.playerpage.PlayerPageForm
import com.musicone.playerpage.PlayerPageInsets
import androidx.compose.ui.unit.dp

/** 要截的一张图：哪种形态、处在什么状态。[states] 里的键打开，前面加 ! 表示关上。 */
internal data class PlayerShot(val form: String, val states: Set<String> = emptySet(), val playing: Boolean = true, val dark: Boolean = true,
    val positionMs: Long? = null, val seekMs: Long? = null, val elapsedMs: Long? = null, val inspect: Boolean = false, val outline: Boolean = false)

/** 渲染用的屏幕，尺寸以 dp 计，已经转到页面朝向。 */
internal class PreviewDevice(val form: String, val width: Float, val height: Float, val density: Float, val insets: PlayerPageInsets,
    val cornerDp: Float, /** 挖孔在竖屏窗口里的位置（像素）。 */ val cutout: Rect?) {
    val widthPx get() = (width * density).toInt()
    val heightPx get() = (height * density).toInt()
    /** 页面相对竖屏窗口转过的角度，与真页面的左右横屏一致。 */
    val rotation get() = when (form) { "phoneLandscape" -> 90; "phoneLandscapeReverse" -> -90; else -> 0 }
    val pageForm get() = when {
        form == "phonePortrait" -> PlayerPageForm.PHONE_PORTRAIT
        form.startsWith("phone") -> PlayerPageForm.PHONE_LANDSCAPE
        else -> PlayerPageForm.TABLET
    }
}

private const val PHONE_DENSITY = 2f
private const val TABLET_DENSITY = 1.5f

/** 用户这台设备能对上的形态用它自己的尺寸、圆角和挖孔，其余用常见尺寸。 */
internal fun previewDevice(context: Context, form: String): PreviewDevice {
    val phone = form.startsWith("phone")
    val config = context.resources.configuration
    val own = isPhonePlayerConfiguration(config) == phone
    val metrics = context.resources.displayMetrics
    val sides = listOf(metrics.widthPixels, metrics.heightPixels).map { it / metrics.density }.sorted()
    // 分屏或折叠屏外屏量到的比例不像整块屏幕时，也改用常见尺寸。
    val fits = own && sides[1] / sides[0] in 1.2f..2.4f
    val short = if (fits) sides[0].coerceIn(if (phone) 320f..480f else 600f..1000f) else if (phone) 411f else 800f
    val long = if (fits) sides[1].coerceIn(if (phone) 600f..1080f else 900f..1400f) else if (phone) 891f else 1280f
    val density = if (phone) PHONE_DENSITY else TABLET_DENSITY
    val cutout = if (own && phone) PlayerScreenCutout.bounds?.let { hole ->
        val scale = density / metrics.density
        Rect(hole.left * scale, hole.top * scale, hole.right * scale, hole.bottom * scale) } else null
    val bar = maxOf(28f, (cutout?.bottom ?: 0f) / density + 4f)
    val corner = if (own) MiniPlayerSurfaceCorner.screenDp else if (phone) 24f else 16f
    val portrait = form.endsWith("Portrait")
    val insets = when {
        !phone -> PlayerPageInsets(0.dp, 28.dp, 0.dp, 20.dp)
        portrait -> PlayerPageInsets(0.dp, bar.dp, 0.dp, 24.dp)
        else -> PlayerPageInsets(bar.dp, 0.dp, bar.dp, 0.dp)
    }
    return PreviewDevice(form, if (portrait) short else long, if (portrait) long else short, density, insets, corner, cutout)
}

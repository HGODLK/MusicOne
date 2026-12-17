package com.musicone

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color


internal val MusicOneColors = lightColorScheme(
    primary = Color(0xFFFF7867),
    onPrimary = Color(0xFF321416),
    primaryContainer = Color(0xFFFFE4DE),
    onPrimaryContainer = Color(0xFF5D2021),
    secondary = Color(0xFF5ABFA7),
    background = Color.White,
    onBackground = Color(0xFF19202C),
    surface = Color.White,
    onSurface = Color(0xFF19202C),
    surfaceVariant = Color(0xFFF4F5F7),
    onSurfaceVariant = Color(0xFF687181),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color(0xFFF3F4F6),
    surfaceContainerHigh = Color(0xFFECEEF2),
    surfaceContainerHighest = Color(0xFFE5E8ED),
    outline = Color(0xFFDCE0E6),
    outlineVariant = Color(0xFFE4E7ED),
    surfaceTint = Color.Transparent,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicOneTheme(content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    ExperiencePreferences.initialize(context)
    // 必须在首次用到内置字体家族之前，内置字体才能改走解压文件
    BundledFontFiles.initialize(context)
    CustomFontStore.initialize(context)
    ClassicFontStore.initialize(context)
    val dark = useDarkTheme(ExperiencePreferences.options.alwaysDark, androidx.compose.foundation.isSystemInDarkTheme())
    val fontMode = ExperiencePreferences.options.fontMode
    val customConfig = CustomFontStore.config
    val customRevision = CustomFontStore.revision
    val compositeCustomFamily = if (fontMode == AppFontMode.CUSTOM) {
        CustomFontStore.compositeUiFontFamily(context, customConfig, customRevision)
    } else null
    CompositionLocalProvider(
        LocalIndication provides NoRippleIndication,
        LocalRippleConfiguration provides null,
    ) {
        MaterialTheme(
            colorScheme = if (dark) MusicOneDarkColors else MusicOneColors,
            typography = musicOneTypography(fontMode, customConfig, customRevision, compositeCustomFamily),
        ) {
            CompositionLocalProvider(
                LocalTextStyle provides MaterialTheme.typography.bodyLarge,
                androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                content = content,
            )
        }
    }
}

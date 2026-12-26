package com.musicone

/** 自定义字体页里歌词实际用到的字体，没绑定或字体已删除的语言不计入。 */
private fun CustomFontConfig.boundLyricFonts(): Map<MusicOneScript, String> = buildMap {
    MusicOneScript.entries.forEach { script -> resolveLyricFontId(script)?.let { put(script, it) } }
}

/** 桌面歌词单独选用的字体；没有单独选过或字体已不在时返回 null，此时沿用自定义歌词字体。 */
internal fun DesktopLyricsConfig.ownFont(fonts: CustomFontConfig): CustomFontRecord? = fonts.recordById(customFontId)

internal fun CustomFontConfig.hasLyricFonts(): Boolean = boundLyricFonts().isNotEmpty()

/** “自定义”只在设置过自定义歌词字体，或桌面歌词单独选用的字体还在时出现。 */
internal fun DesktopLyricsConfig.fontChoices(fonts: CustomFontConfig): List<DesktopLyricsFont> =
    DesktopLyricsFont.entries.filter { it != DesktopLyricsFont.CUSTOM || fonts.hasLyricFonts() || ownFont(fonts) != null }

/**
 * 自定义字体变化后同步桌面歌词：改了歌词字体就覆盖桌面歌词，以最后一次修改为准；
 * 删除字体不算修改，只清掉失效的单独选择；没有任何自定义字体可用时回到跟随应用。
 */
internal fun DesktopLyricsConfig.afterCustomFontChange(before: CustomFontConfig, after: CustomFontConfig): DesktopLyricsConfig {
    val lyricFonts = after.boundLyricFonts()
    val deleted = before.records.any { after.recordById(it.id) == null }
    val edited = !deleted && before.boundLyricFonts() != lyricFonts
    val next = when {
        edited && lyricFonts.isNotEmpty() -> copy(font = DesktopLyricsFont.CUSTOM, customFontId = null)
        edited || ownFont(after) == null -> copy(customFontId = null)
        else -> this
    }
    return if (next.font == DesktopLyricsFont.CUSTOM && next.customFontId == null && lyricFonts.isEmpty())
        next.copy(font = DesktopLyricsFont.FOLLOW_APP) else next
}

/** 字体当前用在哪些地方，包含桌面歌词的单独选择，移除前提示用。 */
internal fun customFontBindings(fontId: String): List<String> = CustomFontStore.config.boundLabels(fontId) +
    listOfNotNull("桌面歌词".takeIf { DesktopLyricsOptions.config.value.customFontId == fontId })

package com.musicone

import android.content.Context
import android.graphics.Typeface
import android.os.LocaleList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LocaleSpan
import android.text.style.TypefaceSpan
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private const val DESKTOP_FONT_WEIGHT = 600

/** 按文字所属语言取字体，规则与应用歌词一致；没有 SemiBold 的语言由系统合成加粗。 */
@RequiresApi(31)
internal class DesktopLyricTypefaces private constructor(private val faces: Map<MusicOneScript, Typeface>,
    /** 这些语言共用一份字体，要标上语言才会用当地字形。 */
    private val localized: Set<MusicOneScript> = emptySet()) {
    val default: Typeface get() = faces[MusicOneScript.SC] ?: systemFace()

    fun styled(text: String): CharSequence {
        if (text.isEmpty()) return text
        val hasArabic = containsArabicOrPersian(text)
        if (faces.isEmpty() && !hasArabic) return text
        val script = musicOneScriptOf(text)
        val result = SpannableString(text)
        val arabicLocale = if (hasArabic) LocaleList(Locale.forLanguageTag(arabicOrPersianLocaleTag(text))) else null
        for (run in musicOneScriptRuns(text, script)) {
            faces[run.script]?.let {
                result.setSpan(TypefaceSpan(it), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.script == MusicOneScript.ARABIC && arabicLocale != null) {
                result.setSpan(LocaleSpan(arabicLocale), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.script in localized) CJK_LOCALES[run.script]?.let {
                result.setSpan(LocaleSpan(it), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return result
    }

    companion object {
        private val CJK_LOCALES = mapOf(MusicOneScript.SC to "zh-Hans", MusicOneScript.TC to "zh-Hant",
            MusicOneScript.JA to "ja", MusicOneScript.KO to "ko").mapValues { LocaleList(Locale.forLanguageTag(it.value)) }

        fun systemFace(): Typeface = Typeface.create(Typeface.DEFAULT, DESKTOP_FONT_WEIGHT, false)

        val system by lazy { DesktopLyricTypefaces(emptyMap()) }

        /** 字体文件较大，读取放在后台，读完再整体换上。[ownFont] 是桌面歌词单独选用的字体，只在自定义模式下有效。 */
        suspend fun load(context: Context, mode: AppFontMode, ownFont: String? = null): DesktopLyricTypefaces = when (mode) {
            AppFontMode.SYSTEM -> system
            AppFontMode.DEFAULT -> load(context, mapOf(
                MusicOneScript.SC to R.font.sarasa_ui_sc_semibold, MusicOneScript.LATIN to R.font.sarasa_ui_sc_semibold,
                MusicOneScript.TC to R.font.sarasa_ui_tc_regular, MusicOneScript.JA to R.font.sarasa_ui_j_regular,
                MusicOneScript.KO to R.font.sarasa_ui_k_regular, MusicOneScript.ARABIC to R.font.vazirmatn_semibold))
            AppFontMode.CLASSIC -> loadClassic(context)
            AppFontMode.CUSTOM -> loadCustom(context, ownFont)
        }

        /** 没有宋体或读不出来的文字用默认字体。 */
        private suspend fun loadClassic(context: Context): DesktopLyricTypefaces = withContext(Dispatchers.IO) {
            ClassicFontStore.initialize(context)
            val families = ClassicFontStore.families ?: return@withContext load(context, AppFontMode.DEFAULT)
            val faces = HashMap<MusicOneScript, Typeface>()
            if (families.sharedHan) families.typeface(MusicOneScript.SC)?.let { han -> CJK_LOCALES.keys.forEach { faces[it] = han } }
            for (script in MusicOneScript.entries) if (script !in faces) families.typeface(script)?.let { faces[script] = emphasized(script, it) }
            if (faces.size < MusicOneScript.entries.size) {
                for ((script, face) in load(context, AppFontMode.DEFAULT).faces) faces.getOrPut(script) { face }
            }
            DesktopLyricTypefaces(faces, if (families.sharedHan) CJK_LOCALES.keys else emptySet())
        }

        private suspend fun loadCustom(context: Context, ownFont: String?): DesktopLyricTypefaces = withContext(Dispatchers.IO) {
            CustomFontStore.initialize(context)
            val customConfig = CustomFontStore.config
            val own = customConfig.recordById(ownFont)?.id
            val base = load(context, customConfig.fallback.asBaseFontMode())
            val baseFaces = base.faces.toMutableMap()
            val localized = base.localized.toMutableSet()
            for (script in MusicOneScript.entries) {
                val id = own ?: customConfig.resolveLyricFontId(script) ?: continue
                CustomFontStore.typeface(id, DESKTOP_FONT_WEIGHT)?.let { baseFaces[script] = it; localized -= script }
            }
            DesktopLyricTypefaces(baseFaces, localized)
        }

        private suspend fun load(context: Context, ids: Map<MusicOneScript, Int>): DesktopLyricTypefaces = withContext(Dispatchers.IO) {
            try {
                DesktopLyricTypefaces(ids.mapValues { (script, id) ->
                    emphasized(script, BundledFontFiles.typeface(context, id))
                })
            } catch (_: android.content.res.Resources.NotFoundException) { system }
        }

        /** 简体、西文和阿拉伯／波斯文件本身就是 SemiBold，其余只有常规字重，由系统合成加粗。 */
        private fun emphasized(script: MusicOneScript, face: Typeface): Typeface = when (script) {
            MusicOneScript.SC, MusicOneScript.LATIN, MusicOneScript.ARABIC -> face
            else -> Typeface.create(face, DESKTOP_FONT_WEIGHT, false)
        }
    }
}

package com.musicone

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import java.io.File

/** 用到这个字重时才读文件；Compose 自带的 Font(File) 一创建就会加载。 */
private data class ClassicFont(val file: File, override val weight: FontWeight) :
    AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style get() = FontStyle.Normal

    private object Loader : TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface =
            runCatching { Typeface.createFromFile((font as ClassicFont).file) }.getOrNull() ?: Typeface.DEFAULT

        override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface = loadBlocking(context, font)
    }
}

/** 经典观感的字族。只记下文件位置，字体由系统映射进来，不占 Java 堆；没有对应文字的字体时返回 null，由调用处用更纱。 */
internal interface ClassicFontFamilies {
    /** 中日韩共用一份字体，要标上语言才会用当地字形。 */
    val sharedHan: Boolean
    fun family(script: MusicOneScript): FontFamily?
    /** 展示标题里的西文。 */
    val displayLatin: FontFamily?
    /** 桌面歌词用的字体：有 SemiBold 就用 SemiBold。 */
    fun typeface(script: MusicOneScript): Typeface?
}

/** 下载好的完整包。 */
internal class DownloadedClassicFamilies(private val dir: File) : ClassicFontFamilies {
    private fun font(file: ClassicFontFile, weight: FontWeight) = ClassicFont(File(dir, file.name), weight)

    val han = FontFamily(font(ClassicFontPack.hanRegular, FontWeight.Normal),
        font(ClassicFontPack.hanMedium, FontWeight.Medium), font(ClassicFontPack.hanSemiBold, FontWeight.SemiBold))
    val latin = FontFamily(font(ClassicFontPack.latinRegular, FontWeight.Normal),
        font(ClassicFontPack.latinSemiBold, FontWeight.SemiBold))
    private val arabic = FontFamily(font(ClassicFontPack.arabicRegular, FontWeight.Normal),
        font(ClassicFontPack.arabicMedium, FontWeight.Medium), font(ClassicFontPack.arabicSemiBold, FontWeight.SemiBold))
    override val displayLatin = FontFamily(font(ClassicFontPack.latinDisplay, FontWeight.Normal))
    override val sharedHan get() = true

    override fun family(script: MusicOneScript): FontFamily = when (script) {
        MusicOneScript.LATIN -> latin
        MusicOneScript.ARABIC -> arabic
        else -> han
    }

    override fun typeface(script: MusicOneScript): Typeface? = typefaceOf(File(dir, when (script) {
        MusicOneScript.LATIN -> ClassicFontPack.latinSemiBold
        MusicOneScript.ARABIC -> ClassicFontPack.arabicSemiBold
        else -> ClassicFontPack.hanSemiBold
    }.name))
}

/** 更新时保留下来的旧宋体，可能不齐：整种文字都没有就返回 null，只缺某个字重时那个字重用更纱。 */
internal class KeptClassicFamilies(private val kept: KeptClassicFonts) : ClassicFontFamilies {
    override val sharedHan get() = false

    private fun build(vararg slots: Triple<String, FontWeight, Int>): FontFamily? {
        val files = slots.map { kept.file(it.first) }
        if (files.all { it == null }) return null
        return FontFamily(slots.mapIndexed { index, (_, weight, fallback) ->
            files[index]?.let { ClassicFont(it, weight) } ?: BundledFontFiles.font(fallback, weight)
        })
    }

    private val families = mapOf(
        MusicOneScript.SC to build(Triple("source_han_serif_sc_regular", FontWeight.Normal, R.font.sarasa_ui_sc_regular),
            Triple("source_han_serif_sc_medium", FontWeight.Medium, R.font.sarasa_ui_sc_semibold),
            Triple("source_han_serif_sc_semibold", FontWeight.SemiBold, R.font.sarasa_ui_sc_semibold)),
        MusicOneScript.TC to build(Triple("source_han_serif_tc_regular", FontWeight.Normal, R.font.sarasa_ui_tc_regular)),
        MusicOneScript.JA to build(Triple("source_han_serif_j_regular", FontWeight.Normal, R.font.sarasa_ui_j_regular)),
        MusicOneScript.KO to build(Triple("source_han_serif_k_regular", FontWeight.Normal, R.font.sarasa_ui_k_regular)),
        MusicOneScript.LATIN to build(Triple("source_serif_4_regular", FontWeight.Normal, R.font.sarasa_ui_sc_regular),
            Triple("source_serif_4_semibold", FontWeight.SemiBold, R.font.sarasa_ui_sc_semibold)),
        MusicOneScript.ARABIC to build(Triple("noto_naskh_arabic_regular", FontWeight.Normal, R.font.vazirmatn_regular),
            Triple("noto_naskh_arabic_medium", FontWeight.Medium, R.font.vazirmatn_semibold),
            Triple("noto_naskh_arabic_semibold", FontWeight.SemiBold, R.font.vazirmatn_semibold)),
    )
    override val displayLatin = build(Triple("source_serif_4_display_regular", FontWeight.Normal, R.font.sarasa_ui_sc_regular))
        ?: families[MusicOneScript.LATIN]

    override fun family(script: MusicOneScript): FontFamily? = families[script]

    override fun typeface(script: MusicOneScript): Typeface? = kept.file(when (script) {
        MusicOneScript.SC -> "source_han_serif_sc_semibold"
        MusicOneScript.TC -> "source_han_serif_tc_regular"
        MusicOneScript.JA -> "source_han_serif_j_regular"
        MusicOneScript.KO -> "source_han_serif_k_regular"
        MusicOneScript.LATIN -> "source_serif_4_semibold"
        MusicOneScript.ARABIC -> "noto_naskh_arabic_semibold"
    })?.let(::typefaceOf)
}

private fun typefaceOf(file: File): Typeface? = runCatching { Typeface.createFromFile(file) }.getOrNull()

/** [FULL] 已下载完整包；[KEPT] 只有更新时保留下来的旧宋体；[NONE] 都没有。 */
internal enum class ClassicFontState { FULL, KEPT, NONE }

/**
 * 手机上现有的经典字体。一个都没有时 [families] 为空，所有用到它的地方回落更纱黑体；
 * 设置里选着经典也不改动，等用户下载。
 */
internal object ClassicFontStore {
    var families by mutableStateOf<ClassicFontFamilies?>(null)
        private set
    var state by mutableStateOf(ClassicFontState.NONE)
        private set
    /** 字体内容每变一次加一，见 [fontContentRevision]。 */
    var revision by mutableLongStateOf(0L)
        private set

    private var dir: File? = null
    private var files = ClassicFontPack.files
    private val kept get() = KeptClassicFonts(File(requireNotNull(dir), KeptClassicFonts.DIRECTORY))

    private fun directory(context: Context) = File(context.applicationContext.noBackupFilesDir, "classic_fonts")
    fun keptDirectory(context: Context) = File(directory(context), KeptClassicFonts.DIRECTORY)

    /** 只核对文件是否齐全，不读取字体内容。字体不进系统备份：体积会挤掉其他设置的备份额度。 */
    fun initialize(context: Context) {
        if (dir != null) return
        // 覆盖更新后的第一次启动要先由它把旧宋体挪过来。
        BundledFontFiles.initialize(context)
        attach(directory(context))
    }

    @Synchronized
    internal fun attach(directory: File, required: List<ClassicFontFile> = ClassicFontPack.files) {
        dir = directory
        files = required
        val next = when {
            installer { _, _, _ -> }.complete() -> ClassicFontState.FULL
            kept.present -> ClassicFontState.KEPT
            else -> ClassicFontState.NONE
        }
        families = when (next) {
            ClassicFontState.FULL -> DownloadedClassicFamilies(directory)
            ClassicFontState.KEPT -> KeptClassicFamilies(kept)
            ClassicFontState.NONE -> null
        }
        state = next
        revision++
        // 已经映射的部分由系统在没人用时回收。
        if (next == ClassicFontState.FULL) kept.delete()
    }

    fun installer(fetch: suspend (ClassicFontFile, File, (Long) -> Unit) -> Unit) =
        ClassicFontInstaller(requireNotNull(dir) { "字体目录未初始化" }, files, fetch = fetch)

    fun refresh() { dir?.let { attach(it, files) } }

    /** 现有经典字体占用的空间。 */
    fun installedBytes(): Long = when (state) {
        ClassicFontState.FULL -> files.sumOf { it.size }
        ClassicFontState.KEPT -> kept.bytes
        ClassicFontState.NONE -> 0L
    }

    /** 用户主动删除：先让界面离开经典字体再删文件。 */
    fun delete() {
        val options = ExperiencePreferences.options
        if (options.fontMode == AppFontMode.CLASSIC) ExperiencePreferences.update(options.copy(fontMode = AppFontMode.DEFAULT))
        if (CustomFontStore.config.fallback == CustomFontFallback.CLASSIC) CustomFontStore.updateFallback(CustomFontFallback.DEFAULT)
        families = null
        state = ClassicFontState.NONE
        revision++
        dir?.listFiles()?.forEach { it.deleteRecursively() }
    }
}

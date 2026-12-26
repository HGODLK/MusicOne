package com.musicone.playerstyle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

/** 接入规范里的示例会被作者原样复制，直接从文档读取校验，避免与实现脱节。 */
class PlayerGuideTest {
    private companion object { const val GUIDE_SNIPPETS = 5 }

    private val guide = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "接入文档/播放器接入规范.md") }.first { it.isFile }.readText()

    @Test
    fun guideExampleImportsAndCoversPhone() {
        val json = guide.substringAfter("```json").substringBefore("```").trim()
        val pack = MscsArchive.read(json.byteInputStream())
        assertEquals(setOf("phonePortrait", "phoneLandscape", "phoneLandscapeReverse"), pack.manifest.declaredForms())
        assertNotNull(mscsLayout(pack, "phonePortrait"))
        assertNotNull(mscsLayout(pack, "phoneLandscape"))
    }

    /** 后面的片段都是完整的布局对象，套进最小清单后必须能直接导入。 */
    @Test
    fun guideFragmentsAreValidLayouts() {
        val fragments = guide.split("```json").drop(2).map { it.substringBefore("```").trim() }
            .filterNot { "schemaVersion" in it }
        assertEquals(2, fragments.size)
        fragments.forEach { layout ->
            val pack = MscsArchive.read("""{"format":"musicone-player","schemaVersion":1,"id":"g","name":"g",
                "layouts":{"phonePortrait":$layout}}""".byteInputStream())
            assertNotNull(mscsLayout(pack, "phonePortrait"))
        }
    }

    @Test
    fun guideFullExampleImports() {
        val examples = guide.split("```json").drop(2).map { it.substringBefore("```").trim() }.filter { "schemaVersion" in it }
        assertEquals(2, examples.size)
        examples.forEach { json -> assertNotNull(mscsLayout(MscsArchive.read(json.byteInputStream()), "phonePortrait")) }
    }

    /** 零散示例是元素数组，逐个套进清单校验并解析。 */
    @Test
    fun guideSnippetsImport() {
        val snippets = guide.replace("\r\n", "\n").split("```js\n[{ \"id\"").drop(1).map { "[{ \"id\"" + it.substringBefore("```") }
        assertEquals(GUIDE_SNIPPETS, snippets.size)
        snippets.forEach { elements ->
            val pack = MscsArchive.read("""{"format":"musicone-player","schemaVersion":1,"id":"g","name":"g",
                "states":[{"key":"more"}],"layouts":{"phonePortrait":{"elements":$elements}}}""".byteInputStream())
            assertNotNull(parseMscsLayout(requireNotNull(mscsLayout(pack, "phonePortrait")), emptyMap(), setOf("more")))
        }
    }

    /** 每个字段都要在文档里查得到。 */
    @Test
    fun guideListsEveryField() {
        val missing = (MSCS_EXTENDED_TYPES + MSCS_EXTENDED_BACKGROUNDS + MSCS_EXTENDED_SETTINGS + MSCS_HOST_STATES + MSCS_HOST_FLAGS +
            MSCS_PLAIN_ACTIONS + MSCS_MOTION_EVENTS + MSCS_STOP_MODES + MSCS_TRACK_START_FIELDS + MSCS_EXTENDED_NUMBERS.keys +
            MSCS_EXTENDED_STYLE_NUMBERS.keys + MSCS_EXTENDED_STYLE_COLORS + MSCS_EXTENDED_STYLE_FLAGS +
            MSCS_EXTENDED_STYLE_IMAGES + MSCS_TRACK_TRANSITIONS + MSCS_STACK_DIRECTIONS + MSCS_STACK_ARRANGES + MSCS_STACK_ALIGNS +
            MSCS_STACK_SPACES + MSCS_LIMIT_FIELDS + listOf(MSCS_ASPECT) + MSCS_SPRING_NUMBERS.keys + MSCS_LEAVE + MSCS_FITS + MSCS_SHAPES + MSCS_GRADIENTS +
            MscsGesture.entries.map { it.field } + MscsProperty.entries.map { it.field } + MscsCurve.entries.map { it.field } +
            MSCS_TEXT_FIELDS.map { "{$it}" })
            .filterNot { "`$it`" in guide }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun guideListsEveryElementAndAnchor() {
        val missing = (MSCS_ELEMENT_TYPES + MSCS_ELEMENT_ANCHORS + MSCS_BACKGROUND_TYPES + MSCS_SETTING_TYPES + MSCS_LAYOUT_FORMS +
            MSCS_STYLE_NUMBERS.keys + MSCS_STYLE_COLORS + MSCS_STYLE_FLAGS + MSCS_STYLE_ALIGNS +
            MSCS_COVER_COLORS.map { MSCS_COVER_PREFIX + it })
            .filterNot { "`$it`" in guide }
        assertEquals(emptyList<String>(), missing)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidContentColorIsRejected() {
        val json = guide.substringAfter("```json").substringBefore("```").trim()
            .replaceFirst("\"phonePortrait\": {", "\"phonePortrait\": { \"contentColor\": \"red\",")
        MscsArchive.read(json.byteInputStream())
    }
}

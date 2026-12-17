package com.musicone.playerstyle

import com.musicone.ExperienceOptions
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 用户偏好作为只读条件：能读、不能改，没提到就不读取设置。 */
class MscsHostPrefsTest {
    private fun pack(body: String, extra: String = "") = MscsPackage(JSONObject("""{"format":"musicone-player","schemaVersion":1,
        "id":"p","name":"p"$extra,"layouts":{"phonePortrait":{"elements":[{"id":"a","type":"title"$body}]}}}"""), emptyMap())
        .also(::validateMscs)

    @Test fun conditionsFollowTheOptions() {
        val all = MSCS_HOST_PREFS.keys
        fun active(options: ExperienceOptions) = mscsActivePrefs(all) { options }
        assertTrue(active(ExperienceOptions()).isEmpty())
        assertEquals(setOf("pref.noBlur", "pref.noLyricBlur", "pref.noControlsBlur"), active(ExperienceOptions(disableBlur = true)))
        assertEquals(setOf("pref.noLyricBlur"), active(ExperienceOptions(disableLyricBlur = true)))
        assertEquals(setOf("pref.compact", "pref.reduceMotion", "pref.noWordHighlight"),
            active(ExperienceOptions(compactPlayerControls = true, reduceMotion = true, verbatimLyricAnimation = false)))
    }

    @Test fun optionsAreOnlyReadWhenMentioned() {
        val plain = mscsMentionedStates(pack(""","visibleWhen":"@lyrics""""))
        assertTrue(mscsActivePrefs(plain) { throw AssertionError("没提到偏好就不该读设置") }.isEmpty())
        val used = mscsMentionedStates(pack(""","visibleWhen":"!@pref.compact""""))
        assertEquals(setOf("pref.compact"), mscsActivePrefs(used) { ExperienceOptions(compactPlayerControls = true, reduceMotion = true) })
    }

    @Test fun usableInStatesAndVisibility() {
        val layout = pack(""","opacity":1,"visibleWhen":["!@pref.reduceMotion"],"states":{"pref.compact+lyrics":{"opacity":0.5}}""")
            .manifest.getJSONObject("layouts").getJSONObject("phonePortrait")
        fun scene(vararg active: String) = mscsRenderElements(parseMscsLayout(layout, emptyMap(), active.toSet()).elements, emptyMap(), active.toSet())
        assertEquals(.5f, scene("pref.compact", "lyrics").single().spec.opacity, 0f)
        assertEquals(1f, scene("pref.compact").single().spec.opacity, 0f)
        assertTrue(scene("pref.reduceMotion").isEmpty())
    }

    @Test fun preferencesCannotBeChangedByThePlayer() {
        assertThrows(IllegalArgumentException::class.java) { pack(""","tap":"toggle:pref.compact"""") }
        assertThrows(IllegalArgumentException::class.java) { pack(""","drag":{"state":"pref.compact","direction":"up"}""") }
        assertThrows(IllegalArgumentException::class.java) { pack(""","visibleWhen":"@pref.unknown"""") }
    }
}

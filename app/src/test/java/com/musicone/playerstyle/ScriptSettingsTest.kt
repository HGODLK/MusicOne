package com.musicone.playerstyle

import org.junit.Assert.*
import org.junit.Test

class ScriptSettingsTest {
    private val definitions = listOf(
        MscsSettingDefinition("enabled", "开启", MscsSettingType.SWITCH, false),
        MscsSettingDefinition("angle", "角度", MscsSettingType.SLIDER, 19f, 12f, 36f),
        MscsSettingDefinition("ink", "颜色", MscsSettingType.COLOR, "#112233"),
        MscsSettingDefinition("style", "风格", MscsSettingType.CHOICE, "白", options = listOf("白","青")),
        MscsSettingDefinition("image", "图", MscsSettingType.IMAGE, "assets/test.jpg")
    )
    private val raw = mutableMapOf<String, String>()
    private var writes = 0
    private val store = MscsValueStore(raw::get) { k,v -> raw[k] = v; writes++ }
    private val api = ScriptSettings("one", definitions)
    private fun set(k:String, t:String, v:String) = listOf("prefSet", k, t, v)

    @Test fun typedSettingsIsolateStylesAndResetTogether() {
        api.refresh(store.read("one", definitions))
        assertFalse(api.snapshot.contains("assets"))
        assertTrue(api.snapshot.contains("enabled\tboolean\tfalse"))
        assertTrue(api.commit(store, listOf(set("enabled","boolean","true"),set("angle","number","25"),
            set("style","string","青"),set("ink","string","#116CBE"))))
        assertEquals(1, writes)
        assertEquals(true,store.read("one",definitions)["enabled"])
        assertEquals(false,store.read("two",definitions)["enabled"])
        assertTrue(api.snapshot.contains("angle\tnumber\t25"))
        assertTrue(api.commit(store, listOf(listOf("prefReset","angle"),listOf("prefReset","style"))))
        assertEquals(2,writes)
        assertEquals(19f,store.read("one",definitions)["angle"])
        assertEquals("白",store.read("one",definitions)["style"])
        assertEquals("#116CBE",store.read("one",definitions)["ink"])
    }

    @Test fun rejectWholeBatchOnInvalidField() {
        val good = set("angle","number","22")
        for (bad in listOf(set("angle","number","37"),set("angle","number","NaN"),
            set("angle","string","22"),set("enabled","number","1"),set("style","string","无"),
            set("image","string","a"),set("typo","string","a"),set("ink","string","white"),
            listOf("prefReset","image"))) {
            assertFalse(api.commit(store,listOf(good,bad)))
        }
        assertFalse(ScriptSettings("preview",definitions).commit(store,listOf(good)))
        assertEquals(0,writes)
    }
}

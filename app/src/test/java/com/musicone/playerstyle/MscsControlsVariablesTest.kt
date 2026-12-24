package com.musicone.playerstyle

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MscsControlsVariablesTest {
    private fun layout(variables: String) = JSONObject("""{"variables":$variables}""")

    @Test fun turningKeepsSharedVariablesAndClosingRestoresDefaults() {
        val portrait = layout("""{"shape":1,"mode":2,"only":3}""")
        val landscape = layout("""{"shape":1,"mode":true,"wide":4}""")
        val controls = MscsControls()
        controls.configure(portrait)
        for (name in listOf("shape", "mode", "only")) controls.setScriptVariable(name, "9")
        controls.configure(landscape)
        assertEquals(9f, controls.read("@var.shape"))
        assertEquals(1f, controls.read("@var.mode"))
        assertEquals(4f, controls.read("@var.wide"))
        // 关闭播放页会用同一份布局重新配置
        controls.configure(landscape)
        assertEquals(1f, controls.read("@var.shape"))
    }
}

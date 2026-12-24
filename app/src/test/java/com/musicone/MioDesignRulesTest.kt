package com.musicone

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MioDesignRulesTest {
    @Test fun taskRulesFollowRealPlayerWork() {
        fun user(text: String) = JSONObject().put("role", "user").put("content", text)
        assertTrue(mioDesignTask(listOf(user("帮我改这个脚本"))))
        assertFalse(mioDesignTask(listOf(user("播放音乐"), JSONObject().put("role","tool").put("content","播放器"))))
        val call = JSONObject("""{"role":"assistant","tool_calls":[{"function":{"name":"player_list"}}]}""")
        assertTrue(mioDesignTask(listOf(call, user("照这个改"))))
        assertFalse(mioDesignTask(listOf(call, user("听歌"), user("下一首"), user("暂停"))))
    }
}

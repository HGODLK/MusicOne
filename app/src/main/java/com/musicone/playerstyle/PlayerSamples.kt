package com.musicone.playerstyle

import java.net.URLEncoder

/** 公开仓库里的测试播放器；[name] 同时是文件名，[id] 与包内清单一致，用来判断是否已导入。 */
internal data class PlayerSample(val name: String, val id: String) {
    val url: String get() = SAMPLE_ROOT + listOf("测试播放器", "播放器", "$name.mscs").joinToString("/") {
        URLEncoder.encode(it, "UTF-8").replace("+", "%20")
    }
}

private const val SAMPLE_ROOT = "https://raw.githubusercontent.com/HGODLK/MusicOne/main/"

/** 弹窗里的顺序。 */
internal val PLAYER_SAMPLES = listOf(
    PlayerSample("DeepSeek V4.1 Flash 1214", "foldline.deepseek-v4.1-flash-1214"),
    PlayerSample("Claude Opus 5.5", "neiye.claude-opus-5.5"),
    PlayerSample("GPT 6.3 Astra（疑似AM）", "apple.fluid.gpt-6.3-astra-improved"),
    PlayerSample("GPT 6.3 Astra Classic iPod", "musicone.classic.lcd"),
    PlayerSample("MiMo V2.6 Pro", "liusheng.mimo-v2.6-pro"),
    PlayerSample("MiniMax M4", "liubai.minimax-m4.v3"),
    PlayerSample("Claude Sonnet 5.5", "claude-opus-5-5-claude-duet.shuye"),
    PlayerSample("GPT 6.2 Sol", "liner-notes.gpt-6.2-sol.pressings"),
    PlayerSample("Gemini 4 Neon", "yinjian.v3.gemini-4-neon"),
    PlayerSample("Qwen 4 Max", "qwen4max.darkroom-ii"),
    PlayerSample("Kimi K3.1 Pro", "liubai.kimi-k3.1-pro.v3"),
    PlayerSample("GLM 5.4", "glm-5.4.interlude"),
    PlayerSample("Hunyuan 4", "hunyuan4.liner"),
    PlayerSample("Doubao 2.2 Turbo", "doubao-2.2-turbo.adagio"),
    PlayerSample("Step 5", "step5.inkisle.v3"),
    PlayerSample("Grok 4.8", "grok-4.8.vinyl"),
)

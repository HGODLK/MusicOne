package com.musicone

internal const val MIO_DESIGN_RULES = """
播放器设计任务遵循以下规则，普通音乐对话忽略。
- 继承当前任务。明确要求修改脚本、优化或修复时直接在对应草稿执行并验证，已有目标草稿就复用。检查是执行中的一步，不以“要不要我改”收尾。单独要求看看、评价、讨论或先不改时只回答所问，不擅自改动。仅在工具无法查清且会实质改变结果时提问。保留原生安装、覆盖、删除与切换权限边界。
- 局部修改保持原作布局、色彩和交互，别顺带重做。新设计先分析参考图的构图、层级、对齐、留白、材质和主要操作，按实际可用宽高、安全区、字体和触摸范围排版。沿用统一的间距和强调色，避免堆叠同质卡片。窄屏优先保留重点和可读字号。
- 示例数据、出血、蒙版、歌词渐隐、跑马灯、图层重叠、图标视觉尺寸都不能单独证明缺陷。核对实际热区、动态帧及控件行为，区分确认的问题、推测和审美偏好。不要要求手机一行容纳任意长度文字。
- 自绘先确定坐标系、单位、锚点和几何关系。路径与跟随点共享采样和时间源，区分音频波形和数学曲线。优先用宿主信号与声明式绘制，缓存静态部分，避免定时轮询、全屏离屏叠层和每帧跨进程重算。脚本先核实入口、事件和变量是否生效。
- 查规范后局部编辑。校验失败保留原稿，按具体错误自行修正。通过后查看实际渲染，动态问题用录制对比起点、中间帧、终点及打断衔接。按需验证长短歌名、拖动与暂停。缺少视觉或运行证据就明确说明。交付草稿卡片，简述实际变化和未验证项。
"""

/** 只看近期用户任务和真实工具名，不把歌曲、网页或工具输出当作任务指令。 */
internal fun mioDesignTask(history: List<org.json.JSONObject>): Boolean {
    var rounds = 0
    for (entry in history.asReversed()) {
        when (entry.optString("role")) {
            "user" -> {
                if (++rounds > 2) return false
                val text = entry.opt("content") as? String ?: continue
                if (designWords.any { text.contains(it, ignoreCase = true) }) return true
            }
            "assistant" -> {
                val calls = entry.optJSONArray("tool_calls") ?: continue
                for (i in 0 until calls.length()) {
                    val name = calls.optJSONObject(i)?.optJSONObject("function")?.optString("name") ?: continue
                    if (name.startsWith("player_") || name == "show_player_draft" || name.startsWith("preset_")) return true
                }
            }
        }
    }
    return false
}

private val designWords = listOf("播放器", "播放页", "进度条", "封面动效", "脚本", "界面设计", "MSCS", "Luau", "可颂")

package com.musicone.stats

internal enum class Scene {
    MARK, BRAND, SOURCES, MIX, MIO, PLAYER, NEW_YEAR, CALENDAR, TREND, SONG, ARTIST, ALBUMS,
    RANK, DISCOVERY, CLOCK, SHARE, ENDS, WALL, SUMMARY, NEXT_YEAR, CAKE, WISH
}

internal data class Tile(
    val title: String, val detail: String = "", val keys: List<String> = emptyList(), val count: Int = 0,
    val face: Boolean = false,
)

internal data class Slide(
    val scene: Scene, val label: String = "", val title: String = "", val body: String = "",
    val figures: List<Pair<String, String>> = emptyList(), val tabs: List<String> = emptyList(),
    val action: String = "", val next: String = "下一页", val tiles: List<Tile> = emptyList(),
    val values: List<Long> = emptyList(), val offset: Int = 0, val selected: Int = -1,
    val category: Int = 0, val pinEnds: Boolean = false, val stamp: String = "", val total: String = "", val caption: String = "",
)

internal val prompts = listOf("按我的收藏，推荐三首歌","把收藏里的慢歌整理成歌单","给这首歌的歌词加上翻译",
    "找一版逐字歌词","下一首，接一首相似的歌","点评一下我的听歌品味","把播放页的歌词放大一点")

internal val introScenes = listOf(Scene.BRAND, Scene.SOURCES, Scene.MIX, Scene.MIO, Scene.PLAYER)

internal fun intro(scene: Scene, choice: Int): Slide = when (scene) {
    Scene.BRAND -> Slide(scene, title = "MusicOne", body = "初次见面。")
    Scene.SOURCES -> Slide(scene, "音源管理", "多音源",
        if (choice == 0) "导入音源包，选择常用平台并登录账号。" else "按音源支持的方式导入内容、订阅收藏夹。",
        tabs = listOf("主音源", "补充音源"), selected = choice)
    Scene.MIX -> Slide(scene, "歌曲菜单  /  添加到综合歌单", "跨平台收藏", "不同平台的歌，放进同一张综合歌单。\n歌单保存在本机。",
        action = if (choice == 0) "查看各自来源" else "加入综合歌单", next = "认识 Mio", selected = choice)
    Scene.MIO -> Slide(scene, "设置  /  Mio", "你的音乐助手", "找歌、整理歌单、翻译歌词、定制页面。",
        action = "「" + prompts[choice] + "」  ↻", next = "定制播放页")
    else -> Slide(scene, "设置  /  播放器管理", "自定义播放页", "让 Mio 做一版，先试玩，再启用。\n也能导入 .mscs 播放器。",
        action = "⇄　切换布局", next = "开始聆听", selected = choice)
}

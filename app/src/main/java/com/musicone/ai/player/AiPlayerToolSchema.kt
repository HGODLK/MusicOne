package com.musicone

import com.musicone.playerstyle.MSCS_LAYOUT_FORMS
import org.json.JSONArray
import org.json.JSONObject

/** 只读不写的播放器工具；重新生成回复时也能用。 */
internal val AI_PLAYER_READS = mioMediaNames.keys + setOf(
    "player_list", "player_read", "player_guide", "player_draft_check", "player_snapshot",
    "show_player_draft", "show_images", "preset_list",
)

private val FORMS = "形态：${MSCS_LAYOUT_FORMS.joinToString("/")}"

/** 播放器草稿工具的声明。 */
internal fun aiPlayerToolSchema(): List<JSONObject> {
    fun string(description: String) = JSONObject().put("type", "string").put("description", description)
    fun anyObject(description: String) = JSONObject().put("type", "object").put("description", description)
    fun tool(name: String, description: String, properties: Map<String, JSONObject> = emptyMap(), required: List<String> = emptyList()) =
        JSONObject().put("type", "function").put("function", JSONObject().put("name", name).put("description", description)
            .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject(properties)).put("required", JSONArray(required))))
    val operation = JSONObject().put("type", "object").put("properties", JSONObject()
        .put("op", string("put_element新增或整个替换/update_element改部分字段/remove_element/move_element/set_layout改背景等整页字段/put_form写整张布局/copy_form/remove_form/set_manifest改名称、设置、状态等清单字段/put_asset把图片或视频编号存入草稿素材/remove_asset移除草稿素材/put_luau写入进阶脚本并启用可颂/use_preset把预设整份复制进播放器"))
        .put("preset", string("use_preset的预设库id或预设草稿id")).put("as", string("use_preset的引用名，组件写成“引用名.组件名”，同名再引用即更新"))
        .put("source", string("put_luau的完整Luau源码，先查可颂脚本规范"))
        .put("frames", JSONObject().put("type", "boolean").put("description", "逻辑脚本按需订阅 frame，优先使用声明式绑定"))
        .put("mode", string("put_luau 可选 logic（页面逻辑，API 2，无需 viewport）或 viewport（原画布脚本）"))
        .put("lyrics", JSONObject().put("type", "boolean").put("description", "put_luau 开启 API 2 歌词表 e.lyrics，可自行取播放行、拖动目标行和逐字数据"))
        .put("form", JSONObject().put("description", "$FORMS；写数组可同时改几个").put("anyOf", JSONArray()
            .put(JSONObject().put("type", "string")).put(JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))))
        .put("id", string("元素id；不同分组里重名时写“分组id/元素id”")).put("element", anyObject("put_element的完整元素"))
        .put("changes", anyObject("只写要改的字段，对象逐层合并，null删除，数组整个替换")).put("layout", anyObject("put_form的完整布局"))
        .put("parent", string("放进哪个group/stack/queueList，空为最外层")).put("before", string("插到哪个同层元素之前")).put("after", string("插到哪个同层元素之后，越靠后越在上层"))
        .put("from", string("copy_form的来源形态")).put("to", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "copy_form的目标形态"))
        .put("path", string("put_asset/remove_asset的草稿素材路径，如assets/bg.jpg")).put("mediaId", string("put_asset用原始图片或视频编号，路径后缀与原件一致")).put("imageId", string("兼容旧图片编号")))
        .put("required", JSONArray(listOf("op")))
    return listOf(
        tool("player_list", "列出可用的自定义播放页、各设备当前所选，以及已有草稿（可跨会话继续）。"),
        tool("player_read", "读草稿或现有播放器：不写form给清单和元素目录，写form给该形态布局，再写element只给一个元素。", mapOf(
            "target" to string("draftId，或player_list返回的播放器key"), "form" to string(FORMS), "element" to string("元素id")), listOf("target")),
        tool("player_guide", "按现有作品能力和需求选择。自绘、动态绑定和脚本查可颂进阶章节。读播放器接入规范的一节。不写section返回目录；不确定字段怎么写时先查再写。", mapOf(
            "section" to string("目录里的标题"), "cursor" to string("上一页nextCursor"))),
        tool("player_draft_create", "新建播放器草稿。写from则复制现有播放器，原件不变；不写则从一张基础布局开始。kind=preset时新建只含组件的预设草稿。", mapOf(
            "from" to string("播放器key"), "name" to string("播放器或预设名称"), "form" to string("空白草稿的第一个形态，默认phonePortrait"),
            "kind" to string("player（默认）或preset"))),
        tool("preset_list", "列出预设库里的预设（组件和主题变量名）。预设是可复用的组件包，播放器用use_preset整份复制后引用。"),
        tool("preset_save", "把检查通过的预设草稿存进预设库，同id覆盖更新。", mapOf("draftId" to string("预设草稿id")), listOf("draftId")),
        tool("preset_delete", "从预设库删除一个预设，已引用它的播放器不受影响；只在用户明确要求时调用。", mapOf("presetId" to string("预设id")), listOf("presetId")),
        tool("player_draft_edit", "按顺序修改草稿并立即保存，返回检查结果。按元素改，不要整份重写；任何一条写错则整批不生效。", mapOf(
            "draftId" to string("草稿id"), "operations" to JSONObject().put("type", "array").put("items", operation)), listOf("draftId", "operations")),
        tool("player_draft_check", "按导入规则检查草稿，一次列出全部错误和被自动收到范围内的数值。", mapOf("draftId" to string("草稿id")), listOf("draftId")),
        tool("player_snapshot", "在后台把草稿或现有播放器画出来截图，日常查看保留默认参数，返回画面引用，调用view_image查看画面。不影响正在用的播放器。", mapOf(
            "target" to string("draftId或播放器key"), "song" to string("sample内置示例（默认，长歌名、逐字歌词和翻译）/current当前歌曲"),
            "shots" to JSONObject().put("type", "array").put("description", "最多5张，不写则截用户当前形态").put("items", JSONObject().put("type", "object")
                .put("properties", JSONObject().put("form", string(FORMS))
                    .put("states", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                        .put("description", "要打开的状态：lyrics歌词页、favorite已收藏，或草稿states里声明的；前加!表示关上"))
                    .put("positionMs", JSONObject().put("type","integer").put("description","模拟播放位置，毫秒"))
                    .put("seekMs", JSONObject().put("type","integer").put("description","模拟拖动目标，毫秒"))
                    .put("elapsedMs", JSONObject().put("type","integer").put("description","固定绘制时钟，毫秒"))
                    .put("outline", JSONObject().put("type","boolean").put("description","叠加青色布局框和橙色变换框，仅调试时启用"))
                    .put("inspect", JSONObject().put("type","boolean").put("description","仅制作验证或排查时开启，返回元素布局、变换后外接框boundsDp（左、上、宽、高）、布局提示、实时信号和数值变量"))
                    .put("playing", JSONObject().put("type", "boolean")).put("dark", JSONObject().put("type", "boolean"))))), listOf("target")),
        tool("player_draft_delete", "删除一份草稿，不能恢复；只在用户明确要求时调用。", mapOf("draftId" to string("草稿id")), listOf("draftId")),
        tool("show_player_draft", "在聊天回复下方展示播放器草稿卡片，附带预览截图以及「试用预览 / 导入并启用 / 导出 .mscs」按钮；草稿做好或改完需要给用户看效果时调用。", mapOf(
            "draftId" to string("草稿id"),
            "imageIds" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                .put("description", "可选：附带展示的截图或图片编号（来自 player_snapshot 返回的 imageId 或用户上传的图片编号）"),
            "note" to string("可选：给用户看的简短说明")), listOf("draftId")),
        tool("show_images", "在聊天回复下方直接展示一组图片或视频（支持 player_snapshot 返回的 imageId 或工作区图片编号），用户点击可查看大图。", mapOf(
            "imageIds" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                .put("description", "要展示的图片或视频编号列表")), listOf("imageIds")),
        tool("prepare_player_install", "准备把草稿导入到播放器管理，并可覆盖同名旧包或立即切换指定设备的播放页；需要用户原生确认，支持撤销。", mapOf(
            "draftId" to string("草稿id"),
            "overwrite" to JSONObject().put("type", "boolean").put("description", "同id自定义播放器已存在时是否覆盖（默认true；false另存为副本）"),
            "slots" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                .put("description", "导入后立即切换的设备槽位：phone/tabletPortrait/tabletLandscape/global；不传默认切换当前设备，传空数组[]表示仅导入不切换")), listOf("draftId")),
        tool("prepare_player_select", "准备把指定设备切换为另一个已有的播放器（内置、音源自带或已导入自定义播放页）；需要用户原生确认，支持撤销。", mapOf(
            "playerKey" to string("player_list 返回的播放器key，如 host:classic、default 或 custom:xxx"),
            "slots" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                .put("description", "要切换的设备槽位：phone/tabletPortrait/tabletLandscape/global；不传默认切换当前设备")), listOf("playerKey")),
    )
}

internal fun aiPlayerToolProgress(name: String): String? = when (name) {
    "player_list", "player_read" -> "正在查看播放器…"
    "player_guide" -> "正在查阅播放器规范…"
    "player_draft_create" -> "正在新建播放器草稿…"
    "player_draft_edit" -> "正在修改播放器草稿…"
    "player_draft_check" -> "正在检查播放器草稿…"
    "player_snapshot" -> "正在查看播放器画面…"
    "player_draft_delete" -> "正在删除播放器草稿…"
    "preset_list" -> "正在查看预设库…"
    "preset_save" -> "正在保存预设…"
    "preset_delete" -> "正在删除预设…"
    "show_player_draft" -> "正在准备草稿展示卡片…"
    "show_images" -> "正在准备图片预览…"
    "prepare_player_install" -> "正在准备导入播放器草稿…"
    "prepare_player_select" -> "正在准备切换播放页…"
    else -> null
}

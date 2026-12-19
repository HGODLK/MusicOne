package com.musicone

import org.json.JSONArray
import org.json.JSONObject

internal val mioMediaNames = mapOf(
    "view_image" to "查看图片", "image_info" to "读取图片信息", "image_analyze" to "分析图片",
    "crop_image" to "智能裁剪", "edit_image" to "加工图片", "video_info" to "读取视频信息",
    "video_overview" to "制作视频概览", "video_frame" to "提取单帧", "video_frames" to "连续取帧",
    "video_crop" to "查看视频局部", "edit_video" to "剪辑视频", "player_record" to "录制播放器动效"
)

internal fun mioMediaSchema(): List<JSONObject> {
    fun prop(type: String, hint: String) = JSONObject().put("type", type).put("description", hint)
    fun s(hint: String) = prop("string", hint)
    fun n(hint: String) = prop("number", hint)
    fun flag(hint: String) = prop("boolean", hint)
    fun list(hint: String) = prop("array", hint).put("items", JSONObject().put("type", "object"))
    val ref = mapOf("id" to s("附件虚拟路径或素材编号"))
    val view = mapOf("view" to flag("明确需要看结果时为 true，默认只返回引用"), "maxSide" to n("输出长边像素，1～4096"))
    val crop = mapOf("region" to prop("object", "像素{x,y,width,height}，unit=percent 用0～100，或{rows,cols,cell}从1按行编号"),
        "width" to n("输出宽，单边等比"), "height" to n("输出高"), "format" to s("png/jpg/webp"), "quality" to n("1～100"))
    val edits = crop + view + mapOf("trim" to flag("去透明或同色边缘"), "diffId" to s("与另一图片比较，仅保留差异范围"),
        "tolerance" to n("边缘/差异通道容差0～255"), "regions" to list("多个区域拼图，各项同region，可另给id"),
        "columns" to n("拼图列数"), "rotate" to n("旋转角度"), "maskId" to s("透明度蒙版"),
        "layers" to list("叠加图层，每项{id,x,y,width,height,opacity(0～1)}，像素坐标"), "timeMs" to n("动图帧时间"))
    val times = mapOf("startMs" to n("起始毫秒"), "endMs" to n("终点毫秒"), "count" to n("均匀采样1～24张"),
        "fps" to n("每秒采样数，和count二选一"))
    val single = mapOf("timeMs" to n("目标毫秒，取最近一帧"))
    val result = mutableListOf<JSONObject>()
    fun add(name: String, fields: Map<String, JSONObject>, hint: String, required: String = "id") {
        result += JSONObject().put("type", "function").put("function", JSONObject().put("name", name)
            .put("description", mioMediaNames.getValue(name) + "。$hint").put("parameters", JSONObject()
                .put("type", "object").put("properties", JSONObject(fields)).put("required", JSONArray().put(required))))
    }
    add("view_image", ref + ("maxSide" to n("查看长边，默认2048，最大4096")), "主动将图像发给视觉模型。")
    add("image_info", ref, "本地读取尺寸、格式和大小。")
    add("image_analyze", ref + mapOf("points" to list("取色坐标{x,y}"), "region" to crop.getValue("region")), "本地计算色板、亮度、对比度和内容边界。")
    add("crop_image", ref + edits, "支持局部放大、网格、去边、差异和拼图。")
    add("edit_image", ref + edits, "裁剪、旋转、缩放、合成、蒙版、格式转换，保留原件。")
    add("video_info", ref, "返回格式、编码、帧率、时长、尺寸、音轨和大小。")
    add("video_overview", ref + times + view, "生成有毫秒标注的联系表。")
    add("video_frame", ref + single + crop + view, "支持视频和动图。")
    add("video_frames", ref + times + crop + view, "最多24帧，按时间顺序返回。")
    add("video_crop", ref + single + crop + view, "裁剪指定时刻的视频帧。")
    add("edit_video", ref + times.filterKeys { it.endsWith("Ms") } + mapOf("mute" to flag("默认静音"),
        "height" to n("输出高度，等比缩放"), "bitrate" to n("视频码率 bps")), "剪辑、压缩或转为 H.264 MP4。")
    add("player_record", mapOf("target" to s("草稿编号"), "form" to s("布局形态"), "durationMs" to n("录制时长500～30000毫秒"),
        "fps" to n("帧率1～60"), "dark" to flag("深色"), "actions" to list("按atMs执行，type为open/close/play/pause/next/previous/seek(fraction)/tap/longPress/swipe，触点x,y,toX,toY为0～1，durationMs为手势时长")),
        "在隔离预览中录制，无声。用视频工具回看，不等于已看过。", "target")
    return result
}

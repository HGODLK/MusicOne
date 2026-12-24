package com.musicone

import android.content.Context
import android.content.res.Configuration
import com.musicone.playerstyle.MSCS_LAYOUT_FORMS
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.MscsPresetStore
import com.musicone.playerstyle.blankPresetManifest
import com.musicone.playerstyle.embedMscsPreset
import com.musicone.playerstyle.isMscsPreset
import com.musicone.playerstyle.mscsPresetSummary
import com.musicone.playerstyle.draft.PlayerPresetSignal
import com.musicone.playerstyle.draft.savePresetDraft
import com.musicone.playerstyle.PlayerChoices
import com.musicone.playerstyle.PlayerStyle
import com.musicone.playerstyle.draft.PlayerDraft
import com.musicone.playerstyle.draft.commitCheckedDraft
import com.musicone.playerstyle.draft.PlayerDraftStoreSignal
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.PlayerWorkspaceFullException
import com.musicone.playerstyle.draft.blankPlayerManifest
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.draftAssets
import com.musicone.playerstyle.draft.draftForms
import com.musicone.playerstyle.draft.draftManifest
import com.musicone.playerstyle.draft.draftOverview
import com.musicone.playerstyle.draft.draftPart
import com.musicone.playerstyle.draft.draftSummary
import com.musicone.playerstyle.draft.editDraft
import com.musicone.playerstyle.listPlayerStyles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Mio 的播放器工具：读写草稿、离屏截图、展示草稿卡片与贴图；导入和切换播放页通过独立确认计划执行。 */
internal class AiPlayerTools(context: Context, private val conversation: () -> String?,
    private val playback: suspend () -> MusicOneUiState? = { null },
    private val showDraft: (AiPlayerDraftCardUi) -> Unit = {},
    private val showImages: (List<String>) -> Unit = {},
    private val plans: AiPlayerPlans = AiPlayerPlans(context)) {
    private val app = context.applicationContext
    private val workspace by lazy { PlayerWorkspace.get(app) }
    private val guide by lazy { AiPlayerGuide(app.assets.open("player/guide.md").bufferedReader().use { it.readText() }) }

    /** 不是播放器工具时返回空。 */
    suspend fun execute(name: String, args: JSONObject, seesImages: suspend () -> Boolean = { false }): JSONObject? = withContext(Dispatchers.IO) {
        try {
            when (name) {
                "player_record" -> recordMioDraft(app, workspace, workspace.pack(draft(args.getString("target"))), currentForm(), args)
                in mioMediaNames -> MioMediaTools(app, workspace).run(name, args, seesImages())
                "player_list" -> list()
                "player_read" -> read(args.getString("target"), args.optional("form"), args.optional("element"))
                "player_guide" -> guide.read(args.optional("section"), args.optional("cursor"))
                "player_draft_create" -> create(args.optional("from"), args.optional("name"), args.optional("form"), args.optional("kind"))
                "preset_list" -> JSONObject().put("presets", JSONArray(MscsPresetStore(app).list().map(::mscsPresetSummary)))
                    .put("note", "引用：在播放器草稿里用 player_draft_edit 的 use_preset，整份复制进播放器，组件名写成“引用名.组件名”")
                "preset_save" -> {
                    val title = savePresetDraft(app, args.getString("draftId"))
                    JSONObject().put("status", "saved").put("title", title)
                }
                "preset_delete" -> {
                    val id = args.getString("presetId")
                    val deleted = MscsPresetStore(app).delete(id)
                    if (deleted) PlayerPresetSignal.bump()
                    JSONObject().put("status", if (deleted) "deleted" else "error").put("presetId", id)
                }
                "player_draft_edit" -> edit(args.getString("draftId"), operations(args))
                "player_draft_check" -> draft(args.getString("draftId")).let { JSONObject().put("draftId", it.id).put("check", checkDraft(workspace.pack(it)).json()) }
                "player_snapshot" -> AiPlayerSnapshotTool(app, workspace, playback).run(
                    args.getString("target").let { target -> workspace.load(target)?.let(workspace::pack)
                        ?: requireNotNull(player(target).load).invoke().let { MscsPackage(draftManifest(it), draftAssets(it)) } },
                    currentForm(), args, seesImages()).put("target", args.getString("target"))
                "player_draft_delete" -> draft(args.getString("draftId")).let {
                    val deleted = workspace.delete(it.id)
                    if (deleted) PlayerDraftStoreSignal.bump()
                    JSONObject().put("status", if (deleted) "deleted" else "error").put("title", it.title) }
                "show_player_draft" -> presentDraft(
                    args.getString("draftId"),
                    args.optJSONArray("imageIds")?.strings().orEmpty(),
                    args.optString("note").trim(),
                )
                "show_images" -> presentImages(args.getJSONArray("imageIds").strings())
                "prepare_player_install" -> plans.prepareInstall(
                    draftId = args.getString("draftId"),
                    overwrite = args.optBoolean("overwrite", true),
                    rawSlots = if (args.has("slots") && !args.isNull("slots")) args.getJSONArray("slots").strings() else null,
                )
                "prepare_player_select" -> plans.prepareSelect(
                    playerKey = args.getString("playerKey"),
                    rawSlots = if (args.has("slots") && !args.isNull("slots")) args.getJSONArray("slots").strings() else null,
                )
                else -> null
            }
        } catch (error: PlayerWorkspaceFullException) {
            throw AiToolInputFailure("workspace_full", error.message.orEmpty())
        }
    }

    private suspend fun list(): JSONObject {
        val styles = listPlayerStyles(app)
        val players = JSONArray(styles.map { style -> JSONObject().put("key", style.key).put("name", style.name).put("author", style.author)
            .put("from", when (style.kind) { "custom" -> "用户导入"; "bundled" -> "音源自带：${style.sourceName}"; else -> "内置" })
            .put("readable", style.load != null).apply { if (style.load != null) put("forms", JSONArray(style.forms.toList())) } })
        val selected = JSONObject().put("phone", choice("phone")).put("tabletPortrait", choice("tabletPortrait")).put("tabletLandscape", choice("tabletLandscape"))
        return JSONObject().put("currentForm", currentForm()).put("players", players).put("selected", selected).put("note", "内置经典页是原生代码，不能读成草稿；default表示跟随主音源")
            .put("drafts", JSONArray(workspace.list().map { draftSummary(it).put("thisConversation", it.conversation == conversation()) }))
            .put("workspaceUsedMB", (workspace.usedBytes() / 1048576.0 * 10).toInt() / 10.0).put("workspaceLimitMB", PlayerWorkspace.LIMIT_BYTES shr 20)
    }

    private fun currentForm(): String = app.resources.configuration.let {
        val landscape = it.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isPhonePlayerConfiguration(it)) if (landscape) "phoneLandscape" else "phonePortrait"
        else if (landscape) "tabletLandscape" else "tabletPortrait"
    }

    /** 没有单独选的设备沿用通用选择。 */
    private fun choice(slot: String) = PlayerChoices.selected(slot).ifBlank { PlayerChoices.selected("global") }

    private suspend fun read(target: String, form: String?, element: String?): JSONObject {
        val source = workspace.load(target) ?: run {
            val style = player(target)
            val pack = requireNotNull(style.load).invoke()
            PlayerDraft(style.key, style.name, style.key, null, 0, 0, 0, draftManifest(pack), draftAssets(pack).mapValues { "" })
        }
        if (form == null && element != null) throw AiToolInputFailure("missing_form", "读单个元素时要写form，可用：${MSCS_LAYOUT_FORMS.joinToString("、")}")
        return (if (form == null) draftOverview(source) else draftPart(source, form, element)).apply {
            if (source.revision == 0) { remove("draftId"); remove("revision"); remove("updatedAt"); put("player", target).put("readOnly", true) }
        }
    }

    private suspend fun player(key: String): PlayerStyle {
        val style = listPlayerStyles(app).firstOrNull { it.key == key }
            ?: throw AiToolInputFailure("unknown_target", "没有这个草稿或播放器：$key，先用player_list查看", aiContinuation("player_list", JSONObject()))
        if (style.load == null) throw AiToolInputFailure("native_player",
            "“${style.name}”是应用的原生页面，不是布局包，读不出清单也不能复制成草稿。可以新建空白草稿仿照它做")
        return style
    }

    private suspend fun create(from: String?, name: String?, form: String?, kind: String?): JSONObject {
        val draft = if (kind == "preset") {
            require(from == null) { "预设草稿从空白开始，不能写 from" }
            workspace.create(blankPresetManifest("mio.preset${System.currentTimeMillis().toString(36)}", name ?: "新预设"),
                emptyMap(), null, conversation())
        } else if (from == null) {
            val first = form ?: MSCS_LAYOUT_FORMS.first()
            require(first in MSCS_LAYOUT_FORMS) { "没有 $first 这种形态，可用：${MSCS_LAYOUT_FORMS.joinToString("、")}" }
            workspace.create(blankPlayerManifest("mio.player${System.currentTimeMillis().toString(36)}", name ?: "新播放器", first), emptyMap(), null, conversation())
        } else {
            val pack = requireNotNull(player(from).load).invoke()
            workspace.create(draftManifest(pack).apply { name?.let { put("name", it) } }, draftAssets(pack), from, conversation())
        }
        PlayerDraftStoreSignal.bump()
        return draftOverview(draft)
    }

    private fun edit(id: String, operations: List<JSONObject>): JSONObject {
        val draft = draft(id)
        require(operations.isNotEmpty()) { "operations 不能为空" }
        val manifestOps = ArrayList<JSONObject>()
        val assetWrites = ArrayList<Pair<String, ByteArray>>()
        val assetRemovals = ArrayList<String>()
        var manifest = JSONObject(draft.manifest.toString())
        val presetFolders = ArrayList<String>()
        // 引用预设要在前后操作之间生效：先结算之前的清单操作，再整份复制预设。
        fun flush() { if (manifestOps.isNotEmpty()) { manifest = editDraft(manifest, manifestOps); manifestOps.clear() } }
        operations.forEachIndexed { index, operation ->
            when (operation.optString("op")) {
                "use_preset" -> {
                    flush()
                    val source = operation.optString("preset").trim()
                    require(source.isNotBlank()) { "operations[$index]：use_preset 必须写 preset（预设库 id 或预设草稿 id）" }
                    val preset = MscsPresetStore(app).load(source)
                        ?: workspace.load(source)?.takeIf { isMscsPreset(it.manifest) }?.let(workspace::pack)
                        ?: throw IllegalArgumentException("operations[$index]：找不到预设 $source，先用 preset_list 查看")
                    val key = operation.optString("as").trim().ifBlank { preset.manifest.optString("id").substringAfterLast('.').replace('-', '_') }
                    manifest = embedMscsPreset(MscsPackage(manifest, emptyMap()), preset, key).manifest
                    val folder = "assets/presets/$key/"
                    presetFolders += folder
                    assetRemovals.removeAll { it.startsWith(folder) }
                    assetWrites.removeAll { it.first.startsWith(folder) }
                    preset.assets.forEach { (path, bytes) -> assetWrites += folder + path.removePrefix("assets/") to bytes }
                }
                "put_luau" -> {
                    flush()
                    val code = operation.getString("source").encodeToByteArray()
                    require(code.size in 1..com.musicone.playerstyle.SCRIPT_LIMIT && code.none { it == 0.toByte() })
                    assetRemovals.removeAll { it == "scripts/main.luau" }
                    assetWrites += "scripts/main.luau" to code
                    val runtime = JSONObject(manifest.optJSONObject("runtime")?.toString() ?: "{}")
                        .put("language", "luau").put("entry", "scripts/main.luau")
                    if (operation.has("mode")) runtime.put("mode", operation.getString("mode"))
                    if (operation.has("frames")) runtime.put("frames", operation.getBoolean("frames"))
                    if (runtime.optString("mode") == "logic") runtime.put("apiVersion", 2)
                    else runtime.remove("frames")
                    if (operation.has("lyrics")) runtime.put("lyrics", operation.getBoolean("lyrics"))
                    if (runtime.optBoolean("lyrics")) runtime.put("apiVersion", 2)
                    else if (!runtime.has("apiVersion")) runtime.put("apiVersion", 1)
                    manifestOps += JSONObject().put("op", "set_manifest").put("changes",
                        JSONObject().put("capability", "croissant").put("runtime", runtime))
                }
                "put_asset" -> {
                    val path = operation.optString("path").trim()
                    val imageId = mioMediaId(operation.optString("mediaId").ifBlank { operation.optString("imageId") })
                    require(path.isNotBlank()) { "operations[$index]：put_asset 必须写 path（例如 assets/bg.jpg）" }
                    require(imageId.isNotBlank()) { "operations[$index]：put_asset 必须写 mediaId（素材编号）" }
                    val bytes = workspace.original(imageId)?.let { file ->
                        require(file.length() <= com.musicone.playerstyle.mscsAssetByteLimit(path)) { "素材过大，请先缩放图片或压缩视频" }
                        if (imageId.isMioVideo()) {
                            require(path.endsWith("." + imageId.split("-")[1], true)) { "视频路径后缀须和原格式相同" }
                            manifest.put("capability", "croissant")
                        }
                        file.readBytes()
                    }
                        ?: throw IllegalArgumentException("operations[$index]：找不到编号为 $imageId 的素材，可能已被清理")
                    assetRemovals.removeAll { it == path }
                    assetWrites += path to bytes
                }
                "remove_asset" -> {
                    val path = operation.optString("path").trim()
                    require(path.isNotBlank()) { "operations[$index]：remove_asset 必须写 path" }
                    assetRemovals += path
                }
                else -> manifestOps += operation
            }
        }
        flush()
        val nextManifest = manifest
        if (nextManifest.optString("capability") == "croissant")
            nextManifest.put("schemaVersion", com.musicone.playerstyle.MSCS_SCHEMA_VERSION)
        val result = workspace.commitCheckedDraft(draft, nextManifest, presetFolders, assetWrites, assetRemovals)
        if (result.optString("status") == "saved") PlayerDraftStoreSignal.bump()
        return result
    }

    private fun presentDraft(id: String, rawImages: List<String>, note: String): JSONObject {
        val item = draft(id)
        val check = checkDraft(workspace.pack(item))
        val validImages = rawImages.mapNotNull(::aiNormalizeMarkdownImageId)
            .filter { workspace.imageFile(it) != null }.distinct()
        val forms = draftForms(item.manifest)
        val card = AiPlayerDraftCardUi(
            draftId = item.id,
            title = item.title.ifBlank { item.id },
            forms = forms,
            checkOk = check.errors.isEmpty(),
            errorCount = check.errors.size,
            images = validImages,
            note = note,
        )
        showDraft(card)
        return JSONObject().put("status", "card_displayed").put("draftId", item.id).put("title", card.title)
            .put("checkOk", card.checkOk).put("errorCount", card.errorCount).put("imageCount", validImages.size)
    }

    private fun presentImages(rawImages: List<String>): JSONObject {
        val valid = rawImages.mapNotNull(::aiNormalizeMarkdownImageId)
            .filter { workspace.imageFile(it) != null }.distinct()
        if (valid.isEmpty()) throw AiToolInputFailure("no_valid_images", "找不到可展示的图片编号，请传入 player_snapshot 返回的 imageId 或用户上传的图片编号")
        showImages(valid)
        return JSONObject().put("status", "images_displayed").put("count", valid.size).put("imageIds", JSONArray(valid))
    }

    private fun draft(id: String): PlayerDraft = workspace.load(id) ?: throw AiToolInputFailure("unknown_draft",
        "没有草稿 $id，已有：${workspace.list().joinToString("、") { "${it.id}（${it.title}）" }.ifEmpty { "无，先用player_draft_create新建" }}")

    private fun operations(args: JSONObject): List<JSONObject> {
        val raw = args.get("operations")
        val array = raw as? JSONArray ?: (raw as? String)?.let { runCatching { JSONArray(it) }.getOrNull() }
            ?: throw AiToolInputFailure("invalid_arguments", "operations必须是数组，每项写op和对应字段")
        return (0 until array.length()).map { index -> array.optJSONObject(index)
            ?: (array.opt(index) as? String)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: throw AiToolInputFailure("invalid_arguments", "operations[$index]必须是对象") }
    }
}

package com.musicone

import android.content.Context
import com.musicone.playerstyle.MscsArchive
import com.musicone.playerstyle.MscsStore
import com.musicone.playerstyle.PlayerChoices
import com.musicone.playerstyle.clearMscsUserData
import com.musicone.playerstyle.declaredForms
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.currentDevicePlayerSlot
import com.musicone.playerstyle.draft.installPlayerDraft
import com.musicone.playerstyle.draft.playerSlotDisplayName
import com.musicone.playerstyle.draft.selectPlayerForSlots
import com.musicone.playerstyle.listPlayerStyles
import com.musicone.playerstyle.playerSupports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

internal const val AI_PLAYER_PLAN_PREFIX = "player-"
private const val MAX_STORED_PLAYER_PLANS = 24

internal fun isAiPlayerPlanId(id: String): Boolean = id.startsWith(AI_PLAYER_PLAN_PREFIX)

internal data class AiStoredPlayerPlan(
    val status: String,
    val kind: String,
    val ui: AiPlanUi,
)

/**
 * 播放器导入、替换与切换的原生确认计划存储。
 * 计划与覆盖前的旧包备份持久化在独立目录中，支持确认幂等恢复与一键撤销。
 */
internal class AiPlayerPlans(private val context: Context, private val rootDir: File = File(context.applicationContext.noBackupFilesDir, "ai_player_plans")) {
    private val app = context.applicationContext

    suspend fun prepareInstall(draftId: String, overwrite: Boolean = true, rawSlots: List<String>? = null): JSONObject = withContext(Dispatchers.IO) {
        val workspace = PlayerWorkspace.get(app)
        val draft = workspace.load(draftId)
            ?: throw AiToolInputFailure("unknown_draft", "找不到草稿 $draftId，请先用 player_list 核对")
        val check = checkDraft(workspace.pack(draft))
        val ready = check.pack
            ?: throw AiToolInputFailure("draft_invalid", "草稿还有 ${check.errors.size} 处错误，请先修复通过后再准备导入")
        val forms = ready.manifest.declaredForms()
        val requestedSlots = (rawSlots ?: listOf(currentDevicePlayerSlot(app))).distinct()
        val slots = requestedSlots.filter { it in VALID_SLOTS }
        if (rawSlots != null && rawSlots.isNotEmpty() && slots.size != requestedSlots.size) {
            throw AiToolInputFailure("invalid_slot", "无效的设备槽位，可用：phone、tabletPortrait、tabletLandscape、global")
        }
        slots.filterNot { it == "global" }.forEach { slot ->
            if (!playerSupports(forms, slot)) {
                throw AiToolInputFailure("unsupported_form", "草稿「${draft.title}」未适配${playerSlotDisplayName(slot)}形态，不能切换为该设备播放页")
            }
        }
        val manifestId = ready.manifest.optString("id")
        val title = ready.manifest.optString("name").ifBlank { draft.title.ifBlank { draft.id } }
        val existed = MscsStore(app).list().firstOrNull { it.optString("id") == manifestId }
        val existedName = existed?.optString("name")?.ifBlank { manifestId }
        val styles = listPlayerStyles(app)
        val slotCurrent = withContext(Dispatchers.Main.immediate) {
            PlayerChoices.init(app)
            slots.associateWith { slot ->
                val key = PlayerChoices.selected(slot).ifBlank { PlayerChoices.selected("global") }
                key to resolveStyleName(styles, key)
            }
        }
        val planId = "${AI_PLAYER_PLAN_PREFIX}install-${UUID.randomUUID().toString().take(8)}"
        val changes = JSONArray()
        changes.put(
            JSONObject()
                .put("title", title)
                .put("label", if (existed != null && overwrite) "覆盖已导入播放页" else if (existed != null) "另存为副本导入" else "导入到播放器管理")
                .put("beforeText", existedName ?: "尚未导入")
                .put("afterText", if (existed != null && !overwrite) "$title 副本" else title),
        )
        slots.forEach { slot ->
            val (_, oldName) = slotCurrent[slot] ?: ("" to "跟随默认")
            changes.put(
                JSONObject()
                    .put("title", "${playerSlotDisplayName(slot)}播放页")
                    .put("label", "当前启用")
                    .put("beforeText", oldName)
                    .put("afterText", if (existed != null && !overwrite) "$title 副本" else title),
            )
        }
        val summary = buildString {
            append(if (existed != null && overwrite) "将用草稿「$title」覆盖已导入的「$existedName」" else "将草稿「$title」导入播放器管理")
            if (slots.isNotEmpty()) append("，并切换${slots.joinToString("、", transform = ::playerSlotDisplayName)}播放页")
            append("。")
        }
        val record = JSONObject()
            .put("planId", planId)
            .put("kind", "player_install")
            .put("status", "pending")
            .put("createdAt", System.currentTimeMillis())
            .put("draftId", draft.id)
            .put("title", title)
            .put("overwrite", overwrite)
            .put("slots", JSONArray(slots))
            .put("summary", summary)
            .put("playerChanges", changes)
        writeRecord(planId, record)
        JSONObject()
            .put("status", "pending")
            .put("planId", planId)
            .put("kind", "player_install")
            .put("title", title)
            .put("overwrite", existed != null && overwrite)
            .put("slots", JSONArray(slots))
            .put("summary", summary)
    }

    suspend fun prepareSelect(playerKey: String, rawSlots: List<String>? = null): JSONObject = withContext(Dispatchers.IO) {
        val styles = listPlayerStyles(app)
        val target = styles.firstOrNull { it.key == playerKey }
            ?: throw AiToolInputFailure("unknown_player", "找不到播放器 $playerKey，请先用 player_list 查看可用播放器")
        val requestedSlots = (rawSlots?.takeIf { it.isNotEmpty() } ?: listOf(currentDevicePlayerSlot(app))).distinct()
        val slots = requestedSlots.filter { it in VALID_SLOTS }
        if (slots.size != requestedSlots.size) {
            throw AiToolInputFailure("invalid_slot", "无效的设备槽位，可用：phone、tabletPortrait、tabletLandscape、global")
        }
        if (playerKey != "default" && playerKey != "host:classic") {
            slots.filterNot { it == "global" }.forEach { slot ->
                if (!playerSupports(target.forms, slot)) {
                    throw AiToolInputFailure("unsupported_form", "「${target.name}」不支持${playerSlotDisplayName(slot)}形态")
                }
            }
        }
        val effectiveSlots = withContext(Dispatchers.Main.immediate) {
            PlayerChoices.init(app)
            slots.mapNotNull { slot ->
                val currentKey = PlayerChoices.selected(slot).ifBlank { PlayerChoices.selected("global") }
                if (currentKey == playerKey) null else slot to resolveStyleName(styles, currentKey)
            }
        }
        if (effectiveSlots.isEmpty()) {
            throw AiToolInputFailure("already_selected", "目标设备当前已经在使用「${target.name}」，无需重复切换")
        }
        val planId = "${AI_PLAYER_PLAN_PREFIX}select-${UUID.randomUUID().toString().take(8)}"
        val changes = JSONArray()
        effectiveSlots.forEach { (slot, oldName) ->
            changes.put(
                JSONObject()
                    .put("title", "${playerSlotDisplayName(slot)}播放页")
                    .put("label", "切换播放页")
                    .put("beforeText", oldName)
                    .put("afterText", target.name),
            )
        }
        val summary = "将${effectiveSlots.joinToString("、") { playerSlotDisplayName(it.first) }}播放页切换为「${target.name}」。"
        val record = JSONObject()
            .put("planId", planId)
            .put("kind", "player_select")
            .put("status", "pending")
            .put("createdAt", System.currentTimeMillis())
            .put("playerKey", playerKey)
            .put("targetName", target.name)
            .put("slots", JSONArray(effectiveSlots.map { it.first }))
            .put("summary", summary)
            .put("playerChanges", changes)
        writeRecord(planId, record)
        JSONObject()
            .put("status", "pending")
            .put("planId", planId)
            .put("kind", "player_select")
            .put("playerKey", playerKey)
            .put("targetName", target.name)
            .put("slots", JSONArray(effectiveSlots.map { it.first }))
            .put("summary", summary)
    }

    fun pendingPlan(planId: String): AiStoredPlayerPlan? {
        val record = readRecord(planId) ?: return null
        val kind = record.optString("kind")
        val title = when (kind) {
            "player_install" -> "确认导入播放器草稿"
            "player_select" -> "确认切换播放页"
            "undo" -> "确认撤销播放器修改"
            else -> "确认播放器操作"
        }
        val ui = AiPlanUi(
            id = planId,
            title = title,
            details = emptyList(),
            groups = aiPlayerPlanChangeGroups(record),
            summary = record.optional("summary"),
        )
        return AiStoredPlayerPlan(record.optString("status"), kind, ui)
    }

    suspend fun confirm(planId: String): JSONObject = withContext(Dispatchers.IO) {
        val record = readRecord(planId) ?: throw IllegalStateException("找不到确认计划 $planId")
        val status = record.optString("status")
        if (status == "executed") {
            return@withContext record.optJSONObject("receipt")
                ?: JSONObject().put("status", "executed").put("operationId", planId).put("kind", record.optString("kind"))
        }
        require(status == "pending") { "该确认计划已失效或已取消，请重新生成" }
        when (record.optString("kind")) {
            "player_install" -> executeInstall(planId, record)
            "player_select" -> executeSelect(planId, record)
            "undo" -> executeUndo(planId, record)
            else -> error("未知的播放器确认计划类型")
        }
    }

    fun cancel(planId: String): JSONObject {
        val record = readRecord(planId)
        if (record != null && record.optString("status") == "pending") {
            record.put("status", "cancelled")
            writeRecord(planId, record)
        }
        return JSONObject().put("status", "cancelled").put("planId", planId)
    }

    suspend fun prepareUndo(operationId: String): JSONObject = withContext(Dispatchers.IO) {
        val source = readRecord(operationId)
            ?: throw AiToolInputFailure("unknown_operation", "找不到可撤销的播放器操作 $operationId")
        require(source.optString("status") == "executed" && source.optString("kind") != "undo") {
            "该操作尚未执行或不支持再次撤销"
        }
        val undoId = "${AI_PLAYER_PLAN_PREFIX}undo-${UUID.randomUUID().toString().take(8)}"
        val changes = JSONArray()
        val prevChanges = source.optJSONArray("playerChanges")?.objects().orEmpty()
        prevChanges.forEach { item ->
            changes.put(
                JSONObject()
                    .put("title", item.optString("title"))
                    .put("label", "撤销：${item.optString("label")}")
                    .put("beforeText", item.optString("afterText"))
                    .put("afterText", item.optString("beforeText")),
            )
        }
        val summary = when (source.optString("kind")) {
            "player_install" -> if (source.optBoolean("replacedPrevious")) {
                "将恢复覆盖前的原播放器包与各设备播放页选择。"
            } else {
                "将移除刚导入的「${source.optString("installedTitle", source.optString("title"))}」并恢复原播放页选择。"
            }
            else -> "将恢复切换前的各设备播放页选择。"
        }
        val record = JSONObject()
            .put("planId", undoId)
            .put("kind", "undo")
            .put("status", "pending")
            .put("createdAt", System.currentTimeMillis())
            .put("targetOperationId", operationId)
            .put("summary", summary)
            .put("playerChanges", changes)
        writeRecord(undoId, record)
        JSONObject().put("status", "pending").put("planId", undoId).put("kind", "undo").put("summary", summary)
    }

    private suspend fun executeInstall(planId: String, record: JSONObject): JSONObject {
        val draftId = record.getString("draftId")
        val overwrite = record.optBoolean("overwrite", true)
        val slots = record.optJSONArray("slots")?.strings().orEmpty()
        val result = installPlayerDraft(app, draftId, overwrite = overwrite, slots = slots)
        var backupFileName: String? = null
        result.previousArchiveBytes?.let { bytes ->
            rootDir.mkdirs()
            val name = "$planId.backup.mscs"
            File(rootDir, name).writeBytes(bytes)
            backupFileName = name
        }
        val executedSummary = buildString {
            append(if (result.replacedPrevious) "已覆盖导入「${result.title}」" else "已导入「${result.title}」到播放器管理")
            if (result.appliedSlots.isNotEmpty()) {
                append("，并设为${result.appliedSlots.joinToString("、", transform = ::playerSlotDisplayName)}播放页")
            }
            append("。")
        }
        val receipt = JSONObject()
            .put("status", "executed")
            .put("operationId", planId)
            .put("planId", planId)
            .put("kind", "player_install")
            .put("installedId", result.installedId)
            .put("playerKey", result.playerKey)
            .put("title", result.title)
            .put("replacedPrevious", result.replacedPrevious)
            .put("appliedSlots", JSONArray(result.appliedSlots))
            .put("playerSummary", executedSummary)
            .put("playerChanges", record.optJSONArray("playerChanges") ?: JSONArray())
        record.put("status", "executed")
            .put("installedId", result.installedId)
            .put("installedTitle", result.title)
            .put("playerKey", result.playerKey)
            .put("replacedPrevious", result.replacedPrevious)
            .put("previousChoices", JSONObject(result.previousChoices))
            .put("receipt", receipt)
        backupFileName?.let { record.put("backupFile", it) }
        writeRecord(planId, record)
        return receipt
    }

    private suspend fun executeSelect(planId: String, record: JSONObject): JSONObject {
        val playerKey = record.getString("playerKey")
        val slots = record.optJSONArray("slots")?.strings().orEmpty()
        val (targetName, previousChoices) = selectPlayerForSlots(app, playerKey, slots)
        val executedSummary = "已将${slots.joinToString("、", transform = ::playerSlotDisplayName)}播放页切换为「$targetName」。"
        val receipt = JSONObject()
            .put("status", "executed")
            .put("operationId", planId)
            .put("planId", planId)
            .put("kind", "player_select")
            .put("playerKey", playerKey)
            .put("title", targetName)
            .put("appliedSlots", JSONArray(slots))
            .put("playerSummary", executedSummary)
            .put("playerChanges", record.optJSONArray("playerChanges") ?: JSONArray())
        record.put("status", "executed")
            .put("previousChoices", JSONObject(previousChoices))
            .put("receipt", receipt)
        writeRecord(planId, record)
        return receipt
    }

    private suspend fun executeUndo(planId: String, record: JSONObject): JSONObject {
        val targetId = record.getString("targetOperationId")
        val source = readRecord(targetId)
            ?: throw IllegalStateException("找不到原播放器操作记录，无法撤销")
        val priorChoices = source.optJSONObject("previousChoices")?.let { obj ->
            obj.keys().asSequence().associateWith { obj.optString(it) }
        }.orEmpty()
        if (source.optString("kind") == "player_install") {
            val installedId = source.optString("installedId")
            val backupName = source.optional("backupFile")
            val store = MscsStore(app)
            if (source.optBoolean("replacedPrevious") && backupName != null) {
                val backupFile = File(rootDir, backupName)
                require(backupFile.isFile) { "覆盖前的播放器备份已不存在，无法恢复原包" }
                val oldPack = ByteArrayInputStream(backupFile.readBytes()).use(MscsArchive::read)
                store.save(oldPack, asCopy = false)
            } else if (installedId.isNotBlank()) {
                store.delete(installedId)
                clearMscsUserData(app, "custom:$installedId")
            }
        }
        withContext(Dispatchers.Main.immediate) {
            PlayerChoices.init(app)
            priorChoices.forEach { (slot, previousKey) ->
                if (previousKey.isBlank()) PlayerChoices.select(slot, "default")
                else PlayerChoices.select(slot, previousKey)
            }
            if (source.optString("kind") == "player_install" && !source.optBoolean("replacedPrevious")) {
                val installedKey = source.optString("playerKey")
                if (installedKey.isNotBlank() && priorChoices.isEmpty()) PlayerChoices.remove(installedKey)
            }
        }
        val executedSummary = "已撤销上一次播放器操作，并恢复原有设置。"
        val receipt = JSONObject()
            .put("status", "executed")
            .put("operationId", planId)
            .put("planId", planId)
            .put("kind", "undo")
            .put("playerSummary", executedSummary)
            .put("playerChanges", record.optJSONArray("playerChanges") ?: JSONArray())
        record.put("status", "executed").put("receipt", receipt)
        writeRecord(planId, record)
        return receipt
    }

    private fun resolveStyleName(styles: List<com.musicone.playerstyle.PlayerStyle>, key: String): String =
        styles.firstOrNull { it.key == key }?.name ?: when (key) {
            "", "default" -> "跟随主音源"
            "host:classic" -> "经典"
            else -> key
        }

    private fun recordFile(planId: String): File = File(rootDir, "$planId.json")

    private fun readRecord(planId: String): JSONObject? {
        if (!isAiPlayerPlanId(planId)) return null
        val file = recordFile(planId)
        if (!file.isFile) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun writeRecord(planId: String, record: JSONObject) {
        rootDir.mkdirs()
        val target = recordFile(planId)
        val temp = File(rootDir, "$planId.json.tmp")
        temp.writeText(record.toString())
        if (!temp.renameTo(target)) {
            target.writeText(record.toString())
            temp.delete()
        }
        trimOldPlans()
    }

    private fun trimOldPlans() {
        val jsonFiles = rootDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".json") }
            .sortedByDescending { it.lastModified() }
        if (jsonFiles.size <= MAX_STORED_PLAYER_PLANS) return
        jsonFiles.drop(MAX_STORED_PLAYER_PLANS).forEach { old ->
            val id = old.name.removeSuffix(".json")
            old.delete()
            File(rootDir, "$id.backup.mscs").delete()
        }
    }

    companion object {
        private val VALID_SLOTS = setOf("phone", "tabletPortrait", "tabletLandscape", "global")
    }
}

internal fun aiPlayerPlanChangeGroups(data: JSONObject): List<AiChangeGroupUi> =
    data.optJSONArray("playerChanges")?.objects().orEmpty().map { change ->
        AiChangeGroupUi(
            title = change.optString("title"),
            fields = listOf(
                AiFieldChangeUi(
                    label = change.optString("label"),
                    before = change.optString("beforeText"),
                    after = change.optString("afterText"),
                ),
            ),
        )
    }

internal fun aiPlayerPlanChangeSummary(data: JSONObject, executed: Boolean): String? {
    val explicit = data.optional("playerSummary")
    if (explicit != null) return explicit
    val changes = data.optJSONArray("playerChanges")?.objects().orEmpty()
    if (changes.isEmpty()) return null
    return data.optional("summary") ?: if (executed) "播放器修改已完成。" else "待确认播放器修改。"
}

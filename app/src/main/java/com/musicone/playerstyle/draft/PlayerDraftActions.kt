package com.musicone.playerstyle.draft

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import com.musicone.isPhonePlayerConfiguration
import com.musicone.playerstyle.MscsArchive
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.MscsStore
import com.musicone.playerstyle.PlayerChoices
import com.musicone.playerstyle.declaredForms
import com.musicone.playerstyle.forPlayerImport
import com.musicone.playerstyle.isMscsPreset
import com.musicone.playerstyle.MscsPresetStore
import com.musicone.playerstyle.listPlayerStyles
import com.musicone.playerstyle.playerSlot
import com.musicone.playerstyle.playerSupports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** 预设库变动信号，供播放器管理页刷新预设列表。 */
internal object PlayerPresetSignal {
    private val mutable = MutableStateFlow(0)
    val revision = mutable.asStateFlow()
    fun bump() { mutable.value = mutable.value + 1 }
}

/** 草稿工作区变动信号，供播放器管理页实时刷新草稿列表。 */
internal object PlayerDraftStoreSignal {
    private val mutable = MutableStateFlow(0)
    val revision = mutable.asStateFlow()
    fun bump() { mutable.value = mutable.value + 1 }
}

internal data class PlayerDraftInstallResult(
    val installedId: String,
    val playerKey: String,
    val title: String,
    val replacedPrevious: Boolean,
    val previousArchiveBytes: ByteArray?,
    val previousChoices: Map<String, String>,
    val appliedSlots: List<String>,
)

internal fun playerFormDisplayName(form: String): String = when (form) {
    "phonePortrait" -> "手机竖屏"
    "phoneLandscape" -> "手机横屏"
    "phoneLandscapeReverse" -> "手机反向横屏"
    "tabletPortrait" -> "平板竖屏"
    "tabletLandscape" -> "平板横屏"
    else -> form
}

internal fun playerSlotDisplayName(slot: String): String = when (slot) {
    "phone" -> "手机"
    "tabletPortrait" -> "平板竖屏"
    "tabletLandscape" -> "平板横屏"
    "global" -> "通用默认"
    else -> slot
}

internal fun currentDevicePlayerSlot(context: Context): String {
    val config = context.resources.configuration
    return playerSlot(isPhonePlayerConfiguration(config), config.orientation == Configuration.ORIENTATION_LANDSCAPE)
}

internal fun draftExportFileName(title: String): String {
    val safe = title.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "mio-player" }
    return if (safe.endsWith(".mscs", ignoreCase = true)) safe else "$safe.mscs"
}

/** 校验草稿并导入到 MscsStore，可按需覆盖同 ID 旧包并切换指定设备槽位。 */
internal suspend fun installPlayerDraft(
    context: Context,
    draftId: String,
    overwrite: Boolean = true,
    slots: List<String> = emptyList(),
): PlayerDraftInstallResult {
    val app = context.applicationContext
    val ready = withContext(Dispatchers.IO) {
        val workspace = PlayerWorkspace.get(app)
        val draft = workspace.load(draftId) ?: throw IllegalArgumentException("找不到草稿 $draftId")
        val check = checkDraft(workspace.pack(draft))
        val pack = check.pack ?: throw IllegalArgumentException("草稿还有 ${check.errors.size} 处错误，修复通过后才能导入")
        require(!isMscsPreset(pack.manifest)) { "这是预设草稿，不能当播放器导入；请保存到预设库后在播放器里引用" }
        pack.forPlayerImport()
    }
    val forms = ready.manifest.declaredForms()
    val validSlots = slots.distinct().filter { it in setOf("phone", "tabletPortrait", "tabletLandscape", "global") }
    validSlots.filterNot { it == "global" }.forEach { slot ->
        require(playerSupports(forms, slot)) { "该草稿未适配${playerSlotDisplayName(slot)}形态，不能直接设为${playerSlotDisplayName(slot)}播放页" }
    }
    val manifestId = ready.manifest.optString("id")
    val (installedId, replaced, backupBytes) = withContext(Dispatchers.IO) {
        val store = MscsStore(app)
        val existed = store.list().any { it.optString("id") == manifestId }
        val backup = if (existed && overwrite) {
            runCatching {
                val oldPack = store.load(manifestId)
                ByteArrayOutputStream().also { MscsArchive.write(oldPack, it) }.toByteArray()
            }.getOrNull()
        } else null
        val savedId = store.save(ready, asCopy = existed && !overwrite)
        Triple(savedId, existed && overwrite, backup)
    }
    val key = "custom:$installedId"
    val previousChoices = withContext(Dispatchers.Main.immediate) {
        PlayerChoices.init(app)
        val prior = validSlots.associateWith { PlayerChoices.selected(it) }
        validSlots.forEach { slot -> PlayerChoices.select(slot, key) }
        prior
    }
    val title = ready.manifest.optString("name").ifBlank { installedId }
    return PlayerDraftInstallResult(installedId, key, title, replaced, backupBytes, previousChoices, validSlots)
}

/** 将指定播放器应用到给定设备槽位，返回各槽位原有的选择供撤销使用。 */
internal suspend fun selectPlayerForSlots(
    context: Context,
    playerKey: String,
    slots: List<String>,
): Pair<String, Map<String, String>> {
    val app = context.applicationContext
    val validSlots = slots.distinct().filter { it in setOf("phone", "tabletPortrait", "tabletLandscape", "global") }
    require(validSlots.isNotEmpty()) { "至少指定一个要切换的设备槽位" }
    val styles = listPlayerStyles(app)
    val target = styles.firstOrNull { it.key == playerKey }
        ?: throw IllegalArgumentException("找不到播放器：$playerKey")
    if (playerKey != "default" && playerKey != "host:classic") {
        validSlots.filterNot { it == "global" }.forEach { slot ->
            require(playerSupports(target.forms, slot)) {
                "「${target.name}」不支持${playerSlotDisplayName(slot)}形态"
            }
        }
    }
    val prior = withContext(Dispatchers.Main.immediate) {
        PlayerChoices.init(app)
        val old = validSlots.associateWith { PlayerChoices.selected(it) }
        validSlots.forEach { slot -> PlayerChoices.select(slot, playerKey) }
        old
    }
    return target.name to prior
}

/** 校验草稿并按 .mscs 格式写入用户选定的目标文件。 */
internal suspend fun exportPlayerDraftToUri(context: Context, draftId: String, uri: Uri): String = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val workspace = PlayerWorkspace.get(app)
    val draft = workspace.load(draftId) ?: throw IllegalArgumentException("找不到草稿 $draftId")
    val check = checkDraft(workspace.pack(draft))
    val ready: MscsPackage = check.pack ?: throw IllegalArgumentException("草稿还有 ${check.errors.size} 处错误，修复通过后才能导出")
    val out = app.contentResolver.openOutputStream(uri) ?: throw IllegalArgumentException("无法写入目标文件")
    out.use { MscsArchive.write(ready, it) }
    draft.title.ifBlank { draft.id }
}

/** 把通过检查的预设草稿存进预设库，同 id 覆盖。 */
internal suspend fun savePresetDraft(context: Context, draftId: String): String = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val workspace = PlayerWorkspace.get(app)
    val draft = workspace.load(draftId) ?: throw IllegalArgumentException("找不到草稿 $draftId")
    require(isMscsPreset(draft.manifest)) { "这份草稿是播放器，不是预设" }
    val check = checkDraft(workspace.pack(draft))
    val ready = check.pack ?: throw IllegalArgumentException("预设还有错误：${check.errors.firstOrNull()?.text.orEmpty()}")
    MscsPresetStore(app).save(ready)
    PlayerPresetSignal.bump()
    ready.manifest.optString("name").ifBlank { draft.id }
}

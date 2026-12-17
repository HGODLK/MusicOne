package com.musicone.playerstyle

import android.content.Context
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.musicone.source.runtime.*
import com.musicone.source.sdk.SourceKind
import com.musicone.sourceintegration.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val SOURCE_PLAYER_TAG = "PlayerRegistry"

private val builtIns = listOf(PlayerStyle("default", "跟随主音源", "default"),
    PlayerStyle("host:classic", "经典", "classic", author = "MusicOne"))

internal fun JSONObject.declaredForms(): Set<String> = playerForms.filterTo(mutableSetOf()) {
    optJSONObject("layouts")?.has(it) == true
}.apply { if ("phoneLandscape" in this) add("phoneLandscapeReverse") }

internal fun JSONObject.hasSettings() = (optJSONArray("settings")?.length() ?: 0) > 0

private fun localStyle(store: MscsStore, manifest: JSONObject, revision: Int): PlayerStyle {
    val id = manifest.getString("id")
    return PlayerStyle("custom:$id", manifest.getString("name"), "custom", manifest.optString("author"),
        manifest.optString("version"), manifest.optString("description"), forms = manifest.declaredForms(),
        hasSettings = manifest.hasSettings(), revision = revision,
        load = { withContext(Dispatchers.IO) { store.load(id) } })
}

private fun localStyles(store: MscsStore, revision: Int) =
    store.list().mapNotNull { runCatching { localStyle(store, it, revision) }.getOrNull() }

private fun providedStyles(instances: List<SourceInstance>): List<PlayerStyle> =
    instances.flatMap { instance ->
        val descriptor = instance.entry.descriptor
        val manifest = instance.archive.manifest
        runCatching {
            sourcePlayerStyles(
                sourceId = descriptor.id,
                sourceName = descriptor.name,
                versionName = descriptor.versionName,
                declarations = manifest.players,
                declarationErrors = manifest.playerErrors,
                instance = instance,
                open = { path -> instance.context.assets.open(path) },
            ) { reason -> Log.w(SOURCE_PLAYER_TAG, "音源「${descriptor.name}」播放页已忽略：$reason") }
        }.getOrElse { error ->
            Log.w(SOURCE_PLAYER_TAG, "音源「${descriptor.name}」播放页读取失败：${error.message}")
            emptyList()
        }
    }

/** 不在界面里时一次性读出全部可选播放器，内容与 [rememberPlayerStyles] 相同。 */
internal suspend fun listPlayerStyles(context: Context): List<PlayerStyle> {
    val app = context.applicationContext
    val instances = withContext(Dispatchers.Main.immediate) {
        PlayerChoices.init(app)
        val controller = SourcePackageController.get(app)
        SourceKind.entries.flatMap { controller.available(it) }
    }
    return withContext(Dispatchers.IO) { builtIns + localStyles(MscsStore(app), MscsStore.revision.value) + providedStyles(instances) }
}

@Composable
internal fun rememberPlayerStyles(): List<PlayerStyle> {
    val app = LocalContext.current.applicationContext
    PlayerChoices.init(app)
    val store = remember(app) { MscsStore(app) }
    val revision by MscsStore.revision.collectAsStateWithLifecycle()
    val controller = SourcePackageController.get(app)
    val installed by controller.installed.collectAsStateWithLifecycle()
    val account by SourceApplicationHost.get(app).accountRevision.collectAsStateWithLifecycle()
    val local by produceState(emptyList<PlayerStyle>(), store, revision) {
        val generation = revision
        value = withContext(Dispatchers.IO) { localStyles(store, generation) }
    }
    val provided by produceState(emptyList<PlayerStyle>(), controller, installed, account) {
        val instances = SourceKind.entries.flatMap { controller.available(it) }
        value = withContext(Dispatchers.IO) { providedStyles(instances) }
    }
    return remember(local, provided, installed) {
        builtIns + local + provided.filter { controller.running(it.sourceId.orEmpty()) === it.instance }
    }
}
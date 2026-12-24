package com.musicone

import android.content.Context
import android.content.res.Configuration
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.PlayerWorkspaceFullException
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.draftForms
import com.musicone.playerstyle.preview.PlayerShot
import com.musicone.playerstyle.preview.PlayerSnapshot
import com.musicone.playerstyle.preview.PlayerSnapshotter
import com.musicone.playerstyle.preview.SnapshotUnavailable
import com.musicone.playerstyle.preview.currentSong
import com.musicone.playerstyle.preview.estimateLayout
import com.musicone.playerstyle.preview.requirePreviewStates
import com.musicone.playerstyle.preview.sampleSong
import org.json.JSONArray
import org.json.JSONObject

/** 工具结果里的图片编号。聊天历史只留编号，图片本身在工作区，发请求时才读取。 */
internal const val AI_IMAGE_REFS = "musiconeImages"

/** 截取播放器画面，返回元素的实际位置；仅返回画面引用，由模型决定是否查看。 */
internal class AiPlayerSnapshotTool(private val context: Context, private val workspace: PlayerWorkspace,
    private val playback: suspend () -> MusicOneUiState?) {

    suspend fun run(pack: MscsPackage, currentForm: String, args: JSONObject, seesImages: Boolean): JSONObject {
        val check = checkDraft(pack)
        val ready = check.pack ?: return JSONObject().put("status", "error").put("message", "草稿还有错误，改到检查通过才能截图").put("check", check.json())
        val shots = shots(args, currentForm, draftForms(ready.manifest))
        shots.forEach { requirePreviewStates(ready, it.states) }
        val song = (if (args.optional("song") == "current") currentSong(playback()) else null) ?: sampleSong()
        val images = JSONArray()
        val taken = JSONArray()
        val result = JSONObject().put("song", if (song.fromCurrent) "当前歌曲" else "内置示例歌曲")
        val missed = try {
            PlayerSnapshotter(context).capture(ready, shots, song) { snapshot ->
                val id = try { workspace.addSnapshot(snapshot.image) } catch (_: PlayerWorkspaceFullException) { null }
                id?.let(images::put)
                taken.put(describe(snapshot, id))
            }
        } catch (error: SnapshotUnavailable) {
            return result.put("status", "unavailable").put("imageSeen", false).put("message", error.message)
                .apply {
                    val forms = shots.filter { it.includeDetails }.map { it.form }.distinct()
                    if (forms.isNotEmpty()) put("layouts", JSONArray(forms.map { estimateLayout(context, ready, it).put("form", it) }))
                }
        }
        if (missed > 0) result.put("message", "有 $missed 张没来得及截，可以单独再截")
        return result.put("status", "captured").put("shots", taken).put("imageSeen", false)
            .put("note", if (images.length() == 0) "工作区已满，未保存画面" else if (seesImages) "用 view_image 查看指定 imageId" else "当前未开启视觉能力")
    }

    private fun describe(snapshot: PlayerSnapshot, imageId: String?) = snapshot.shot.previewDetails {
        snapshot.elements.json().put("previewStats", snapshot.previewStats)
    }.put("form", snapshot.shot.form)
        .put("states", JSONArray(snapshot.shot.states.toList())).put("playing", snapshot.shot.playing).put("dark", snapshot.shot.dark)
        .put("outline", snapshot.shot.outline)
        .put("imageAttached", false)
        .apply {
            if (imageId != null) put("imageId", imageId)
            if (snapshot.moving) put("moving", "画面一直在动，这是其中一刻")
        }

    private fun shots(args: JSONObject, currentForm: String, forms: List<String>): List<PlayerShot> {
        val raw = args.opt("shots") as? JSONArray ?: (args.opt("shots") as? String)?.let { runCatching { JSONArray(it) }.getOrNull() }
        val first = if (currentForm in forms) currentForm else forms.first()
        val list = raw?.objects()?.toList().orEmpty().ifEmpty { listOf(JSONObject()) }
        require(list.size <= MAX_SHOTS) { "一次最多截 $MAX_SHOTS 张，其余分几次截" }
        val systemDark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val dark = useDarkTheme(ExperiencePreferences.options.alwaysDark, systemDark)
        return list.map { item ->
            val form = item.optional("form") ?: first
            // 反向横屏没有单独布局时沿用横屏那份。
            require(form in forms || form == "phoneLandscapeReverse" && "phoneLandscape" in forms) {
                "没有 $form 这种形态的布局，已有：${forms.joinToString("、")}" }
            val states = item.optJSONArray("states")?.let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }.orEmpty()
            fun time(key: String) = if (item.isNull(key)) null else item.getLong(key).also { require(it >= 0) }
            PlayerShot(form, states, item.optBoolean("playing", true), item.optBoolean("dark", dark),
                time("positionMs"), time("seekMs"), time("elapsedMs"), item.optBoolean("inspect"), item.optBoolean("outline"))
        }
    }

    private companion object { const val MAX_SHOTS = 5 }
}

private val PlayerShot.includeDetails get() = inspect || outline

internal fun PlayerShot.previewDetails(report: () -> JSONObject): JSONObject =
    if (includeDetails) report() else JSONObject()

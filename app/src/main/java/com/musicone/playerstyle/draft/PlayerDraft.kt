package com.musicone.playerstyle.draft

import com.musicone.playerstyle.MSCS_FORMAT
import com.musicone.playerstyle.MSCS_LAYOUT_FORMS
import com.musicone.playerstyle.MSCS_SCHEMA_VERSION
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.parseMscsJsonObject
import org.json.JSONArray
import org.json.JSONObject

/** 一份播放器草稿。布局都写在清单里；[assets] 是包内路径到内容哈希的对应。 */
internal class PlayerDraft(val id: String, val title: String, val origin: String?, val conversation: String?,
    val createdAt: Long, val updatedAt: Long, val revision: Int, val manifest: JSONObject, val assets: Map<String, String>) {

    fun changed(manifest: JSONObject, now: Long, assets: Map<String, String> = this.assets) = PlayerDraft(
        id, manifest.optString("name").ifBlank { title }, origin, conversation,
        createdAt, now, revision + 1, manifest, assets)

    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("origin", origin).put("conversation", conversation)
        .put("createdAt", createdAt).put("updatedAt", updatedAt).put("revision", revision)
        .put("assets", JSONObject(assets)).put("manifest", manifest)

    companion object {
        fun of(json: JSONObject): PlayerDraft {
            val assets = json.optJSONObject("assets") ?: JSONObject()
            return PlayerDraft(json.getString("id"), json.optString("title"), json.optString("origin").ifBlank { null },
                json.optString("conversation").ifBlank { null }, json.optLong("createdAt"), json.optLong("updatedAt"),
                json.optInt("revision"), json.getJSONObject("manifest"), assets.keys().asSequence().associateWith(assets::getString))
        }
    }
}

/** Mio 做出的播放器统一署名；以后投稿时改用投稿人的 GitHub 账号名。 */
internal const val MIO_PLAYER_AUTHOR = "Mio"

/** 播放器草稿没写作者时补上 Mio；从现有播放器复制来的草稿保留原作者，预设不处理。 */
internal fun withDraftAuthor(manifest: JSONObject): JSONObject {
    if (manifest.optString("format") == MSCS_FORMAT && manifest.optString("author").isBlank()) manifest.put("author", MIO_PLAYER_AUTHOR)
    return manifest
}

/** 空白草稿：[form] 一张能用的基础布局，从这里开始改。 */
internal fun blankPlayerManifest(id: String, name: String, form: String): JSONObject {
    fun element(type: String, x: Double, y: Double, vararg fields: Pair<String, Any>) = JSONObject().put("id", type).put("type", type)
        .put("x", x).put("y", y).apply { fields.forEach { (key, value) -> put(key, value) } }
    val elements = if (form.endsWith("Portrait")) listOf(
        element("artwork", .5, .32, "width" to .78, "height" to .42, "aspectRatio" to 1),
        element("title", .5, .6, "width" to .8, "heightDp" to 36),
        element("artist", .5, .65, "width" to .8, "heightDp" to 28),
        element("progress", .5, .75, "width" to .84, "heightDp" to 24),
        element("controls", .5, .86, "width" to .7, "heightDp" to 72),
    ) else listOf(
        element("artwork", .25, .5, "width" to .38, "height" to .72, "aspectRatio" to 1),
        element("title", .72, .26, "width" to .46, "heightDp" to 36),
        element("artist", .72, .38, "width" to .46, "heightDp" to 28),
        element("progress", .72, .6, "width" to .46, "heightDp" to 24),
        element("controls", .72, .8, "width" to .4, "heightDp" to 64),
    )
    return JSONObject().put("format", MSCS_FORMAT).put("schemaVersion", MSCS_SCHEMA_VERSION).put("capability", "default").put("id", id).put("name", name)
        .put("author", MIO_PLAYER_AUTHOR).put("version", "1.0").put("layouts", JSONObject().put(form, JSONObject().put("contentColor", "@cover.onDark")
            .put("background", JSONObject().put("type", "solid").put("color", "@cover.dark")).put("elements", JSONArray(elements))))
}

/** 把现有播放器的清单拷成草稿用的样子：单独成文件的布局并进清单。 */
internal fun draftManifest(pack: MscsPackage): JSONObject {
    val manifest = JSONObject(pack.manifest.toString())
    val layouts = manifest.optJSONObject("layouts") ?: return manifest
    for (form in MSCS_LAYOUT_FORMS) (layouts.opt(form) as? String)?.let { path ->
        pack.assets[path]?.let { layouts.put(form, parseMscsJsonObject(it, "布局文件 $path")) }
    }
    return manifest
}

/** 草稿里不再需要的资源：布局文件已经并进清单。 */
internal fun draftAssets(pack: MscsPackage): Map<String, ByteArray> = pack.assets.filterKeys { !it.startsWith("layouts/") }

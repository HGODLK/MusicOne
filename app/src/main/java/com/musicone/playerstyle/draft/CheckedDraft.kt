package com.musicone.playerstyle.draft

import com.musicone.playerstyle.MscsPackage
import org.json.JSONArray
import org.json.JSONObject

/** 同一工作区串行提交。候选内容校验失败时不写清单、版本和素材。 */
internal fun PlayerWorkspace.commitCheckedDraft(draft: PlayerDraft, manifest: JSONObject, presetFolders: List<String>,
    writes: List<Pair<String, ByteArray>>, removals: List<String>): JSONObject = synchronized(this) {
    require(load(draft.id)?.revision == draft.revision) { "草稿已变更，请重新读取" }
    val pending = writes.toMap() - removals.toSet()
    val kept = draft.assets.filterKeys { path ->
        path !in pending && path !in removals && presetFolders.none(path::startsWith)
    }
    fun withAssets(assets: Map<String, String>) = PlayerDraft(draft.id, draft.title, draft.origin, draft.conversation,
        draft.createdAt, draft.updatedAt, draft.revision, draft.manifest, assets)
    var current = withAssets(kept)
    val assets = pack(current).assets + pending
    val check = checkDraft(MscsPackage(JSONObject(manifest.toString()), assets))
    val result = JSONObject().put("draftId", draft.id).put("check", check.json())
    if (!check.ok) return@synchronized result.put("status", "error")
        .put("revision", draft.revision).put("message", "整批校验失败，原草稿未变更")
    for ((path, bytes) in pending) current = withAssets(putAsset(current, path, bytes))
    val changed = draft.changed(manifest, System.currentTimeMillis(), current.assets)
    save(changed)
    result.put("status", "saved").put("revision", changed.revision).put("assets", JSONArray(changed.assets.keys.sorted()))
}

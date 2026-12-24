package com.musicone.playerstyle

import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.PlayerWorkspaceFullException
import com.musicone.playerstyle.draft.blankPlayerManifest
import com.musicone.playerstyle.draft.commitCheckedDraft
import com.musicone.playerstyle.draft.checkDraft
import com.musicone.playerstyle.draft.draftLayout
import com.musicone.playerstyle.draft.editDraft
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlayerDraftTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun failedBatchPreservesRevisionManifestAndBlobPool() {
        val workspace = PlayerWorkspace(folder.root)
        val original = workspace.create(blank(), emptyMap(), null, null)
        val before = workspace.usedBytes()
        val bad = blank().put("capability", "croissant").put("schemaVersion", 2)
        draftLayout(bad, "phonePortrait").getJSONArray("elements").getJSONObject(0)
            .put("bind", JSONObject("""{"x":{"from":"@playing","range":[0,1]}}"""))
        val result = workspace.commitCheckedDraft(original, bad, emptyList(),
            listOf("assets/new.png" to byteArrayOf(1,2,3)), emptyList())
        assertEquals("error", result.getString("status"))
        assertEquals(false, result.getJSONObject("check").getBoolean("ok"))
        assertEquals(before, workspace.usedBytes())
        assertEquals(original.revision, workspace.load(original.id)?.revision)
        assertEquals(original.manifest.toString(), workspace.load(original.id)?.manifest.toString())
        val ok = workspace.commitCheckedDraft(original, blank(), emptyList(), emptyList(), emptyList())
        assertEquals("saved", ok.getString("status"))
        assertEquals(original.revision + 1, workspace.load(original.id)?.revision)
    }

    private fun blank() = blankPlayerManifest("mio.test", "测试", "phonePortrait")
    private fun edit(manifest: JSONObject, vararg operations: String) = editDraft(manifest, operations.map(::JSONObject))
    private fun ids(manifest: JSONObject) = draftLayout(manifest, "phonePortrait").getJSONArray("elements").let { array ->
        (0 until array.length()).map { array.getJSONObject(it).getString("id") } }

    @Test fun `工作区满了先删旧快照再删无主图片，草稿留着`() {
        var time = 1_000L
        val workspace = PlayerWorkspace(folder.root, limit = 60_000) { time++ }
        val image = ByteArray(10_000) { it.toByte() }
        val kept = workspace.create(blank(), mapOf("a.png" to image, "b.png" to image), null, null)
        val orphanOwner = workspace.create(blank(), mapOf("c.png" to ByteArray(10_000) { 7 }), null, null)
        // 相同内容只占一份。
        assertTrue(workspace.usedBytes() < 30_000)
        workspace.save(orphanOwner.changed(orphanOwner.manifest, time).let {
            com.musicone.playerstyle.draft.PlayerDraft(it.id, it.title, null, null, it.createdAt, it.updatedAt, it.revision, it.manifest, emptyMap()) })
        val old = workspace.addSnapshot(ByteArray(10_000))
        val recent = workspace.addSnapshot(ByteArray(10_000))
        workspace.create(blank(), mapOf("d.png" to ByteArray(20_000) { 3 }), null, null)
        assertNull(workspace.snapshot(old))
        assertNotNull(workspace.snapshot(recent))
        workspace.create(blank(), mapOf("e.png" to ByteArray(18_000) { 5 }), null, null)
        assertNull(workspace.snapshot(recent))
        assertThrows(PlayerWorkspaceFullException::class.java) { workspace.create(blank(), mapOf("f.png" to ByteArray(30_000) { 9 }), null, null) }
        assertEquals(4, workspace.list().size)
        assertEquals(setOf("a.png", "b.png"), workspace.pack(requireNotNull(workspace.load(kept.id))).assets.keys)
    }

    @Test fun `按元素修改只动写到的地方，出错整批不生效`() {
        val before = blank()
        val changed = edit(before,
            """{"op":"update_element","form":"phonePortrait","id":"title","changes":{"style":{"fontSize":30},"heightDp":null}}""",
            """{"op":"put_element","form":"phonePortrait","element":{"id":"bar","type":"group","x":0.5,"y":0.5,"elements":[]},"before":"title"}""",
            """{"op":"move_element","form":"phonePortrait","id":"controls","parent":"bar"}""",
            """{"op":"update_element","form":"phonePortrait","id":"bar/controls","changes":{"y":0.4}}""",
            """{"op":"move_element","form":"phonePortrait","id":"progress","index":0}""",
            """{"op":"copy_form","from":"phonePortrait","to":["tabletPortrait"]}""")
        assertEquals(listOf("progress", "artwork", "bar", "title", "artist"), ids(changed))
        val title = draftLayout(changed, "tabletPortrait").getJSONArray("elements").getJSONObject(3)
        assertEquals(30, title.getJSONObject("style").getInt("fontSize"))
        assertTrue(!title.has("heightDp"))
        assertEquals(0.4, draftLayout(changed, "phonePortrait").getJSONArray("elements").getJSONObject(2).getJSONArray("elements").getJSONObject(0).getDouble("y"), .0)
        val source = before.toString()
        assertThrows(IllegalArgumentException::class.java) { edit(before,
            """{"op":"remove_element","form":"phonePortrait","id":"title"}""", """{"op":"remove_element","form":"phonePortrait","id":"没有"}""") }
        assertEquals(source, before.toString())
    }

    @Test fun `检查一次列出全部错误，第一条与导入时相同`() {
        val broken = edit(blank(),
            """{"op":"update_element","form":"phonePortrait","id":"title","changes":{"anchor":"middle","style":{"color":"红色"}}}""",
            """{"op":"update_element","form":"phonePortrait","id":"artist","changes":{"relativeTo":"nobody","visibleWhen":"none","opacity":3}}""",
            """{"op":"set_layout","form":"phonePortrait","changes":{"baseColor":"#12"}}""",
            """{"op":"set_manifest","changes":{"settings":[{"key":"size","label":"大小","type":"range"}]}}""")
        val imported = assertThrows(IllegalArgumentException::class.java) { validateMscs(MscsPackage(JSONObject(broken.toString()), emptyMap())) }
        val check = checkDraft(MscsPackage(JSONObject(broken.toString()), emptyMap()))
        assertTrue(imported.message.orEmpty().endsWith(check.errors.first().text))
        assertEquals(setOf("null/null", "null/baseColor", "title/anchor", "title/style.color", "artist/visibleWhen"),
            check.errors.dropLast(1).map { "${it.element}/${it.field}" }.toSet())
        assertTrue("nobody" in check.errors.last().text)
        assertEquals(listOf("artist/opacity/3 → 1"), check.fixes.map { "${it.element}/${it.field}/${it.text}" })
        assertTrue(checkDraft(MscsPackage(blank(), emptyMap())).ok)
    }

    @Test fun `Mio 草稿署名 Mio，模型改不了作者，复制来的保留原作者`() {
        assertEquals("Mio", blank().getString("author"))
        val rejected = assertThrows(IllegalArgumentException::class.java) {
            edit(blank(), """{"op":"set_manifest","changes":{"author":"某模型"}}""")
        }
        assertTrue("author" in rejected.message.orEmpty())
        val workspace = PlayerWorkspace(folder.root)
        val legacy = workspace.create(blank().apply { remove("author") }, emptyMap(), null, null)
        assertEquals("Mio", workspace.pack(legacy).manifest.getString("author"))
        val copied = workspace.create(blank().put("author", "DeepSeek V4.1 Flash 1214"), emptyMap(), "custom:x", null)
        assertEquals("DeepSeek V4.1 Flash 1214", workspace.pack(copied).manifest.getString("author"))
    }

    @Test fun workspaceProtectsUploadsAndContextSnapshotsAndCopiesDraftAsset() {
        val dir = folder.newFolder("upload-test")
        var tick = 1000L
        val protected = mutableSetOf<String>()
        val workspace = PlayerWorkspace(dir, limit = 10_000L, now = { tick++ }).apply {
            setProtectedSnapshotsProvider { protected }
        }
        val oldSnap = workspace.addSnapshot(ByteArray(3_000) { 1 })
        val liveSnap = workspace.addSnapshot(ByteArray(3_000) { 2 })
        protected += liveSnap
        val upload = workspace.addUpload(ByteArray(3_000) { 3 })
        // 再写一张 3KB 图触发淘汰：只能清掉不在上下文里的 oldSnap，保留 liveSnap 和 upload。
        val upload2 = workspace.addUpload(ByteArray(3_000) { 4 })
        assertNull(workspace.snapshot(oldSnap))
        assertNotNull(workspace.snapshot(liveSnap))
        assertNotNull(workspace.imageBytes(upload))
        assertNotNull(workspace.imageBytes(upload2))
        // 空间全部被受保护内容占满时应明确报错。
        assertThrows(PlayerWorkspaceFullException::class.java) { workspace.addUpload(ByteArray(2_000) { 5 }) }
        // 把用户上传图放进草稿素材后，即使删除原上传图，草稿里依然保有独立副本。
        workspace.deleteUploads(listOf(upload2))
        val draft = workspace.create(blank(), emptyMap(), null, "conv-1")
        val nextAssets = workspace.putAsset(draft, "assets/bg.jpg", workspace.imageBytes(upload)!!)
        val saved = draft.changed(draft.manifest, tick++, nextAssets)
        workspace.save(saved)
        workspace.deleteUploads(listOf(upload))
        assertNull(workspace.imageBytes(upload))
        assertEquals(3_000, workspace.pack(workspace.load(saved.id)!!).assets["assets/bg.jpg"]?.size)
    }
}

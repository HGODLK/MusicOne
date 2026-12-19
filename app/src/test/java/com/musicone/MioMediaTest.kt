package com.musicone

import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.preview.PreviewPlan
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class MioMediaTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyExplicitViewsReachModelAndRemainStable() {
        val id = "u-png-4096-2048-5346-f102b9630011"
        val attachment = mioAttachmentText("背景",listOf(id))
        assertTrue(attachment.contains("uploads/$id.png"))
        assertEquals(id,mioMediaId("uploads/$id.png"))
        assertThrows(IllegalArgumentException::class.java) { mioMediaId("../file.png") }
        val history = JSONArray().put(JSONObject().put("role","user").put("content",attachment))
        fun send(): JSONArray = JSONArray(history.toString()).also { attachAiImages(it) { ref -> "data:image/jpeg;base64,$ref" } }
        val prefix = send().getJSONObject(0).toString()
        assertFalse(prefix.contains("image_url"))
        assertEquals(0,aiImageCount(history))
        history.put(JSONObject().put("role","tool").put("content","view_image").put(AI_IMAGE_REFS,JSONArray().put(id)))
        val viewed = send().toString()
        assertTrue(viewed.contains("image_url"))
        assertEquals(viewed,send().toString())
        assertEquals(prefix,send().getJSONObject(0).toString())
        assertEquals(1,aiImageCount(history))
    }

    @Test fun originalAndPreviewHaveOneLifetime() {
        val workspace = PlayerWorkspace(temp.newFolder())
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1,2,3)) }
        val id = workspace.addMedia(file,"webm",1920,1080,byteArrayOf(4))
        assertTrue(id.isMioVideo())
        assertArrayEquals(file.readBytes(),workspace.original(id)!!.readBytes())
        assertArrayEquals(byteArrayOf(4),workspace.imageBytes(id))
        assertNull(workspace.original("../$id"))
        workspace.deleteUploads(listOf(id))
        assertEquals(0L,workspace.usedBytes())
    }

    @Test fun pixelPercentAndGrid() {
        assertEquals(MioRect(10,25,30,50),mioRegion(100,200,JSONObject("""{"x":10,"y":25,"width":30,"height":50}""")))
        assertEquals(MioRect(100,20,150,80),mioRegion(500,200,JSONObject("""{"unit":"percent","x":20,"y":10,"width":30,"height":40}""")))
        assertEquals(MioRect(66,67,34,34),mioRegion(100,101,JSONObject("""{"cell":9}""")))
        assertThrows(IllegalArgumentException::class.java) { mioRegion(100,100,JSONObject("""{"cell":10}""")) }
    }

    @Test fun exactSampleWindowAndGestureBounds() {
        assertEquals(listOf(100L,350L,600L,850L),mioSampleTimes(2000,JSONObject("""{"fps":4,"startMs":100,"endMs":1100}""")))
        assertThrows(IllegalArgumentException::class.java) { mioSampleTimes(30000,JSONObject("""{"fps":10}""")) }
        assertThrows(IllegalArgumentException::class.java) { PreviewPlan(JSONObject("""{"actions":[{"type":"tap","x":-1,"y":0}]}""")) }
        assertThrows(IllegalArgumentException::class.java) { PreviewPlan(JSONObject("""{"actions":[{"type":"swipe","x":0,"y":0,"toX":1,"toY":1},{"type":"play","atMs":100}]}""")) }
    }

    @Test fun processHistorySeparatesProseAndDoesNotRepeatAnimation() {
        val blocks = listOf(MioBlock("reasoning","思考"),MioBlock("text","说明"),MioBlock("tool","查看",tool="view_image",
            media=listOf("u-1")),MioBlock("tool","裁剪",tool="crop_image",failed=true),MioBlock("text","答复"))
        assertEquals(listOf(0..0,1..1,2..3,4..4),mioStages(blocks))
        val row = AiChatMessageUi("old","assistant","说明\n\n答复",blocks=blocks)
        assertEquals(blocks,row.toAiJson().toAiMessage().blocks)
        val memory = MioEntranceMemory(listOf(row)) { 500f }
        assertFalse(memory.claim("old","text"))
        assertTrue(memory.claim("new","text"))
        assertFalse(memory.claim("new","text"))
        assertTrue(memory.claim("new","tool-1"))
        assertTrue(memory.claim("new","tool-2"))
    }

    @Test fun schemaExposesMediaAndDoesNotLeakUi() {
        val functions = mioMediaSchema().map { it.getJSONObject("function").getString("name") }
        assertEquals(mioMediaNames.keys,functions.toSet())
        val checkpoint = JSONObject().put("displayTurnBlocks",JSONArray().put("内部界面"))
        assertFalse(checkpoint.aiPublicCheckpoint().has("displayTurnBlocks"))
    }
}

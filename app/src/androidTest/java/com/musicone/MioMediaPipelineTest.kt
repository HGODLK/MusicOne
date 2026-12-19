package com.musicone

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.blankPlayerManifest
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MioMediaPipelineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val workspace = PlayerWorkspace(File(context.cacheDir,"mio-media-test"))
    private val tools = MioMediaTools(context,workspace)

    @Test fun imageTools() = runBlocking {
        val image = Bitmap.createBitmap(300,200,Bitmap.Config.ARGB_8888)
        image.setPixel(140,75,Color.RED)
        val id = workspace.mioSave(context,image,JSONObject())
        val cropped = tools.run("crop_image",JSONObject().put("id",id).put("trim",true),true)
        assertFalse(cropped.has(AI_IMAGE_REFS))
        assertEquals(1,cropped.getInt("width"))
        val viewed = tools.run("view_image",JSONObject().put("id",id),true)
        assertEquals(id,viewed.getJSONArray(AI_IMAGE_REFS).getString(0))
        assertFalse(tools.run("view_image",JSONObject().put("id",id),false).has(AI_IMAGE_REFS))
        val difference = tools.run("crop_image",JSONObject().put("id",id).put("diffId",id),true)
        assertEquals("identical",difference.getString("status"))
        assertEquals(0,workspace.mioFile(id).mioBitmap(300).getPixel(0,0))
    }

    @Test fun clipAndView() = runBlocking {
        for (ext in listOf("mp4","webm")) {
            val file = File(context.cacheDir,"loop.$ext")
            instrumentation.context.assets.open("mscs-video/loop.$ext").use { input -> file.outputStream().use { input.copyTo(it) } }
            val id = workspace.saveMioVideo(file)
            val args = JSONObject().put("id",id)
            assertTrue(tools.run("video_info",args,true).getLong("durationMs") > 0)
            val frames = tools.run("video_frames",args.put("count",3).put("maxSide",96).put("view",true),true)
            assertEquals(3,frames.getJSONArray(AI_IMAGE_REFS).length())
            val edited = tools.run("edit_video",JSONObject().put("id",id).put("height",128).put("endMs",750),true)
            val info = tools.run("video_info",JSONObject().put("id",edited.getString("videoId")),true)
            assertFalse(info.getBoolean("hasAudio"))
            assertEquals(128,info.getInt("height"))
        }
    }

    @Test fun recordAndReview() = runBlocking {
        val manifest = blankPlayerManifest("preview","测试","phonePortrait")
        val args = JSONObject("""{"durationMs":2600,"fps":20,"actions":[{"type":"tap","atMs":700,"x":0.5,"y":0.86},
            {"type":"next","atMs":1100},{"type":"swipe","atMs":1500,"x":0.2,"y":0.75,"toX":0.6,"toY":0.75},
            {"type":"close","atMs":2100}]}""")
        val video = recordMioDraft(context,workspace,MscsPackage(manifest,emptyMap()),"phonePortrait",args)
        val ref = JSONObject().put("id",video.getString("videoId"))
        val info = tools.run("video_info",ref,true)
        assertTrue(info.getLong("durationMs") > 1000)
        assertFalse(info.getBoolean("hasAudio"))
        val sheet = tools.run("video_overview",ref.put("count",6).put("view",true),true)
        assertEquals(1,sheet.getJSONArray(AI_IMAGE_REFS).length())
        val frames = tools.run("video_frames",ref.put("count",5).put("maxSide",320),true).getJSONArray("imageIds")
        val diff = tools.run("crop_image",JSONObject().put("id",frames.getString(0)).put("diffId",frames.getString(3)),true)
        assertTrue(diff.has("imageId"))
    }
}

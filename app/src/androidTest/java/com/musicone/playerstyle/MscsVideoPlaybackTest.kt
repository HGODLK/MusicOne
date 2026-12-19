package com.musicone.playerstyle

import android.app.Activity
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.musicone.BuildConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MscsVideoPlaybackTest {
    @Test fun mp4() = checkVideo("mp4")
    @Test fun webm() = checkVideo("webm")

    private fun checkVideo(extension: String) {
        assumeTrue(BuildConfig.BUILD_TYPE == "sourceDebug")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val data = instrumentation.context.assets.open("mscs-video/loop.$extension").use { it.readBytes() }
        val posters = MscsVideoPosters()
        val poster = runBlocking { posters.load(data) }
        assertNotNull(poster)
        assertSame(poster, posters.cached(data))
        val intent = Intent().setClassName(instrumentation.targetContext.packageName,
            "com.musicone.validation.LyricDisplayValidationActivity")
        val shown = mutableStateOf(false)
        val visible = mutableStateOf(true)
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            lateinit var root: ComposeView
            scenario.onActivity { activity ->
                root = ComposeView(activity)
                activity.setContentView(root)
                root.setContent {
                    Box(Modifier.size(180.dp, 120.dp).graphicsLayer {
                        alpha = if (shown.value) 1f else .5f
                        rotationZ = 90f
                    }) {
                        if (visible.value) MscsVideoLayer(data, MscsFit.COVER, posters, shown.value)
                    }
                }
            }
            fun timestamp(): Long? {
                var result: Long? = null
                scenario.onActivity { result = root.video()?.surfaceTexture?.timestamp }
                return result
            }
            fun awaitFrame(previous: Long? = null) {
                repeat(80) {
                    Thread.sleep(100)
                    val current = timestamp()
                    if (current != null && current > 0 && current != previous) return
                }
                fail("视频纹理未更新：$extension")
            }
            instrumentation.waitForIdleSync()
            assertNull(timestamp())
            shown.value = true
            awaitFrame()
            Thread.sleep(1200)
            awaitFrame(timestamp())
            shown.value = false
            Thread.sleep(500)
            val held = timestamp()
            assertNotNull(held)
            Thread.sleep(400)
            assertEquals(held, timestamp())
            shown.value = true
            awaitFrame(held)
            visible.value = false
            Thread.sleep(300)
            assertNull(timestamp())
        }
    }

    private fun View.video(): MscsVideoView? {
        if (this is MscsVideoView) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).video()?.let { return it }
        return null
    }
}

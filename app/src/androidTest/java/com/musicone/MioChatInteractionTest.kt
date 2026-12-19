package com.musicone

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.blankPlayerManifest
import com.musicone.playerstyle.preview.PlayerDraftTrialOverlay
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 使用独立宿主和内存对话，不读取用户资料或请求模型。 */
@RunWith(AndroidJUnit4::class)
class MioChatInteractionTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun expandReasoningAndReturnFromTrial() {
        assumeTrue(BuildConfig.BUILD_TYPE=="sourceDebug" && Build.VERSION.SDK_INT>=29)
        val workspace = PlayerWorkspace.get(app)
        val draft = workspace.create(blankPlayerManifest("test","试用样例","phonePortrait"),emptyMap(),null,null)
        val intent = Intent().setClassName(app.packageName,"com.musicone.validation.LyricDisplayValidationActivity")
        val user = AiChatMessageUi("u","user","测试")
        val response = AiChatMessageUi("a","assistant","完成",blocks=listOf(MioBlock("reasoning","分析画面",100),
            MioBlock("tool","查看图片",10,tool="view_image"),MioBlock("text","完成")))
        val screen = mutableStateOf(AiAssistantUiState(messages=listOf(user),running=true,initialized=true))
        var trial by mutableStateOf<String?>(null)
        try {
            ActivityScenario.launch<Activity>(intent).use { scenario ->
                scenario.onActivity { activity ->
                    val root = ComposeView(activity)
                    activity.setContentView(root)
                    root.setContent {
                        MaterialTheme { AiMarkdownEnvironment {
                            Box(Modifier.fillMaxSize()) {
                                AiChatScreen(screen.value,{ if (it is AiUiAction.PreviewDraft) trial=it.draftId },{},Modifier,0.dp) {}
                                trial?.let { PlayerDraftTrialOverlay(it,null) { trial=null } }
                            }
                        } }
                    }
                }
                fun await(label: String,click: Boolean=false) {
                    repeat(80) {
                        var found = false
                        scenario.onActivity {
                            for (window in WindowInspector.getGlobalWindowViews()) {
                                if (window.context.packageName != app.packageName) continue
                                if (window.visit(label,click)) { found=true; break }
                            }
                        }
                        if (found) return
                        Thread.sleep(75)
                    }
                    fail("未找到 $label")
                }
                await("测试")
                screen.value = screen.value.copy(messages=listOf(user,response))
                await("展开思考过程",true)
                await("复制")
                await("收起思考过程",true)
                screen.value = screen.value.copy(running=false,messages=listOf(user,response.copy(
                    draftCard=AiPlayerDraftCardUi(draft.id,"试用样例",listOf("phonePortrait")))))
                await("试用预览",true)
                await("返回")
                Thread.sleep(800)
                await("返回",true)
                repeat(40) { if (trial!=null) Thread.sleep(75) }
                assertNull(trial)
                await("试用预览")
            }
        } finally { workspace.delete(draft.id) }
    }

    private fun View.visit(label: String,click: Boolean): Boolean {
        if (this is RootForTest && semanticsOwner.rootSemanticsNode.match(label,click)) return true
        if (this is ViewGroup) for (i in 0 until childCount) if (getChildAt(i).visit(label,click)) return true
        return false
    }

    private fun SemanticsNode.match(label: String,click: Boolean): Boolean {
        val action = config.getOrNull(SemanticsActions.OnClick)
        if (action?.label==label || config.getOrNull(SemanticsProperties.Text)?.any { it.text==label } == true ||
            config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true) {
            if (!click || action?.action?.invoke()==true) return true
        }
        return children.any { it.match(label,click) }
    }
}

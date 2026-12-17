package com.musicone

import android.content.Context
import android.net.Uri
import com.musicone.playerstyle.draft.PlayerWorkspace
import com.musicone.playerstyle.draft.PlayerWorkspaceFullException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 管理发送前选中的图片：后台缩放压缩进工作区，发送前删除或切换会话时立即清理临时文件。
 */
internal class AiPendingImages(
    private val context: Context,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AiAssistantUiState>,
) {
    private val app = context.applicationContext
    private var job: Job? = null

    fun notifyVisionDisabled() {
        state.update { it.copy(visionNotice = "当前模型未开启视觉能力，请先在 AI 设置中打开“视觉能力”开关。") }
    }

    fun dismissNotice() {
        state.update { it.copy(visionNotice = null) }
    }

    fun pick(uris: List<String>) {
        if (uris.isEmpty()) return
        val current = state.value
        if (!current.currentVisionEnabled) { notifyVisionDisabled(); return }
        if (current.running || current.uploadingImages) return
        val room = AI_MAX_PICK_IMAGES - current.pendingImages.size
        if (room <= 0) {
            state.update { it.copy(visionNotice = "单次最多发送 $AI_MAX_PICK_IMAGES 张图片。") }
            return
        }
        val targets = uris.take(room)
        val overflowed = uris.size > room
        val expectedConversation = current.currentConversationId
        state.update { it.copy(uploadingImages = true, visionNotice = null, error = null) }
        job = scope.launch {
            val added = ArrayList<String>(targets.size)
            var failure: String? = null
            try {
                withContext(Dispatchers.IO) {
                    val workspace = PlayerWorkspace.get(app)
                    for (raw in targets) {
                        val bytes = compressAiUploadImage(app, Uri.parse(raw))
                        added += workspace.addUpload(bytes)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (added.isNotEmpty()) withContext(Dispatchers.IO) { PlayerWorkspace.get(app).deleteUploads(added) }
                throw cancelled
            } catch (full: PlayerWorkspaceFullException) {
                failure = full.message ?: "工作区空间不足（上限 100MB），请清理旧对话或草稿后重试。"
            } catch (error: Exception) {
                failure = error.message ?: "处理所选图片失败，请重试。"
            }
            if (state.value.currentConversationId != expectedConversation) {
                if (added.isNotEmpty()) withContext(Dispatchers.IO) { PlayerWorkspace.get(app).deleteUploads(added) }
                state.update { it.copy(uploadingImages = false) }
                return@launch
            }
            val notice = failure ?: if (overflowed) "单次最多发送 $AI_MAX_PICK_IMAGES 张图片，已自动选取前 $room 张。" else null
            state.update { it.copy(pendingImages = it.pendingImages + added, uploadingImages = false, visionNotice = notice) }
        }
    }

    fun remove(id: String) {
        if (id !in state.value.pendingImages) return
        state.update { it.copy(pendingImages = it.pendingImages.filterNot { item -> item == id }, visionNotice = null) }
        scope.launch(Dispatchers.IO) { PlayerWorkspace.get(app).deleteUploads(listOf(id)) }
    }

    /** 切换或新建会话时清空尚未发送的图片并删掉工作区里的临时文件。 */
    fun discardAll() {
        job?.cancel()
        val stale = state.value.pendingImages
        if (stale.isEmpty()) {
            state.update { it.copy(uploadingImages = false, visionNotice = null) }
            return
        }
        state.update { it.copy(pendingImages = emptyList(), uploadingImages = false, visionNotice = null) }
        scope.launch(Dispatchers.IO) { PlayerWorkspace.get(app).deleteUploads(stale) }
    }
}

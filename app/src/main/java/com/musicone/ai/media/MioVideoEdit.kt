package com.musicone

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import com.musicone.playerstyle.draft.PlayerWorkspace
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONObject

/** 导出只操作工作区副本，取消时先停掉编码器再清理临时文件。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun transcodeMioVideo(context: Context, workspace: PlayerWorkspace, source: File, args: JSONObject): String {
    val duration = source.withMioVideo { it.mioInfo().getLong("durationMs") }
    val start = args.optLong("startMs",0)
    val end = args.optLong("endMs",duration)
    require(start >= 0 && start < end && end <= duration) { "剪辑范围越界" }
    val output = File.createTempFile("mio-export-", ".mp4", context.cacheDir)
    try {
        withContext(Dispatchers.Main.immediate) {
            val input = MediaItem.Builder().setUri(Uri.fromFile(source)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(end).build()).build()
            val edit = EditedMediaItem.Builder(input).setRemoveAudio(args.optBoolean("mute",true))
            val height = args.optInt("height")
            if (height > 0) edit.setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(height.coerceIn(16,4096)))))
            val done = CompletableDeferred<Unit>()
            val builder = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
            if (args.has("bitrate")) {
                val settings = VideoEncoderSettings.Builder().setBitrate(args.getInt("bitrate").also { require(it > 0) }).build()
                builder.setEncoderFactory(DefaultEncoderFactory.Builder(context).setRequestedVideoEncoderSettings(settings).build())
            }
            val transformer = builder.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.complete(Unit) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    done.completeExceptionally(exportException)
                }
            }).build()
            try {
                transformer.start(edit.build(),output.path)
                done.await()
            } finally { if (!done.isCompleted) transformer.cancel() }
        }
        return workspace.saveMioVideo(output)
    } finally { output.delete() }
}

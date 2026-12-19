package com.musicone.playerstyle.preview

import android.media.MediaRecorder
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.musicone.objects
import java.io.File
import kotlinx.coroutines.delay
import org.json.JSONObject

@Suppress("DEPRECATION")
internal fun prepareRecorder(output: File, w: Int, h: Int, fps: Int): MediaRecorder {
    val recorder = MediaRecorder()
    try {
        recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        recorder.setVideoSize(w,h)
        recorder.setVideoFrameRate(fps)
        recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        recorder.setVideoEncodingBitRate((w.toLong()*h*fps/6).coerceIn(1_000_000,20_000_000).toInt())
        recorder.setOutputFile(output.path)
        recorder.prepare()
        return recorder
    } catch (e: Throwable) { recorder.release(); throw e }
}

/** 手势只交给私有虚拟屏中的 Compose 根视图，不注入系统窗口。 */
internal class PreviewPlan(args: JSONObject) {
    val duration = args.optLong("durationMs",4000)
    val fps = args.optInt("fps",30)
    private val actions = args.optJSONArray("actions")?.objects().orEmpty().sortedBy { it.optLong("atMs") }
    init {
        require(duration in 500..30000 && fps in 1..60) { "时长500～30000毫秒，帧率1～60" }
        var until = 0L
        for (action in actions) {
            val at = action.optLong("atMs")
            require(at in until until duration) { "录制动作重叠或超出时长" }
            val type = action.getString("type")
            require(type in setOf("tap","longPress","swipe","play","pause","open","close","next","previous","seek"))
            if (type in setOf("tap","longPress","swipe")) {
                val length = length(action)
                require(length in 1..duration-at)
                until = at+length
                for (key in if (type == "swipe") listOf("x","y","toX","toY") else listOf("x","y"))
                    require(action.getDouble(key) in 0.0..1.0) { "手势坐标必须在0～1" }
            }
            if (type == "seek") require(action.getDouble("fraction") in 0.0..1.0)
        }
    }
    private fun length(action: JSONObject) = action.optLong("durationMs", when(action.getString("type")) {
        "tap" -> 65L
        "longPress" -> 700L
        else -> 350L
    })

    suspend fun perform(root: View, live: LivePreviewActions, check: () -> Unit) {
        val start = SystemClock.uptimeMillis()
        suspend fun waitUntil(ms: Long) {
            while (true) {
                check()
                val left = start + ms - SystemClock.uptimeMillis()
                if (left <= 0) break
                delay(minOf(100L,left))
            }
        }
        for (action in actions) {
            waitUntil(action.optLong("atMs"))
            when (val type = action.getString("type")) {
                "open" -> live.motion.request(true)
                "close" -> live.close()
                "play","pause" -> if (live.playback.state.value.isPlaying != (type=="play")) live.togglePlay()
                "next" -> live.next()
                "previous" -> live.previous()
                "seek" -> live.playback.seekTo(action.getDouble("fraction").toFloat())
                else -> {
                    val down = SystemClock.uptimeMillis()
                    fun send(code: Int, fraction: Double) {
                        fun axis(key: String, to: String, size: Int): Float {
                            val a = action.getDouble(key)
                            return ((a + (action.optDouble(to,a)-a)*fraction)*(size-1)).toFloat()
                        }
                        val event = MotionEvent.obtain(down,SystemClock.uptimeMillis(),code,
                            axis("x","toX",root.width),axis("y","toY",root.height),0)
                        try { root.dispatchTouchEvent(event) } finally { event.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN,0.0)
                    val length = length(action)
                    while (SystemClock.uptimeMillis()-down < length) {
                        delay(16)
                        check()
                        if (type=="swipe") send(MotionEvent.ACTION_MOVE,((SystemClock.uptimeMillis()-down).toDouble()/length).coerceAtMost(1.0))
                    }
                    send(MotionEvent.ACTION_UP,1.0)
                }
            }
        }
        waitUntil(duration)
    }
}

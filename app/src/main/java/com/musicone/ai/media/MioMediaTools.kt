package com.musicone

import android.content.Context
import android.graphics.*
import android.media.MediaExtractor
import android.media.MediaFormat
import com.musicone.playerstyle.draft.PlayerWorkspace
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal fun mioSampleTimes(duration: Long, args: JSONObject): List<Long> {
    val start = args.optLong("startMs", 0)
    val end = args.optLong("endMs", duration)
    require(start >= 0 && start < end && end <= duration) { "取帧范围必须在 0～$duration 毫秒内" }
    val fps = args.optDouble("fps", 0.0)
    require(fps in 0.0..120.0)
    val count = if (fps > 0) ceil((end-start)*fps/1000).toInt() else args.optInt("count", 12)
    require(count in 1..24) { "每次最多取24帧，请缩短范围或降低采样率" }
    return List(count) { i -> start + if (fps > 0) (1000*i/fps).toLong() else (end-start)*i/count }
}

private fun File.videoDetails() = withMioVideo { it.mioInfo() }.apply {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(absolutePath)
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val codec = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!codec.startsWith("video/")) continue
            put("codec", codec)
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) put("fps", format.getInteger(MediaFormat.KEY_FRAME_RATE))
            break
        }
    } finally { extractor.release() }
}

internal class MioMediaTools(private val context: Context, private val workspace: PlayerWorkspace) {
    suspend fun run(name: String, args: JSONObject, vision: Boolean): JSONObject {
        val id = mioMediaId(args.getString("id"))
        val file = workspace.mioFile(id)
        val result = JSONObject().put("sourceId", id).put("bytes", file.length()).put("imageSeen", false)
        val ids = mutableListOf<String>()
        val view = name == "view_image" || args.optBoolean("view")
        val side = args.optInt("maxSide", 2048).coerceIn(1,4096)
        fun save(bitmap: Bitmap) {
            val saved = workspace.mioSave(context, bitmap, args)
            ids += saved
            result.put("width", bitmap.width).put("height", bitmap.height)
        }
        if (view && !vision && name == "view_image") return result.put("status","unavailable").put("message","当前模型未开启视觉能力")
        when (name) {
            "image_info" -> {
                val b = file.mioBounds()
                val swap = file.mioOrientation() in 5..8
                require(b.outWidth > 0) { "请使用 video_info 读取视频" }
                return result.put("width",if (swap) b.outHeight else b.outWidth).put("height",if (swap) b.outWidth else b.outHeight)
                    .put("mime",b.outMimeType).put("estimatedVisionTokens", AI_IMAGE_TOKENS)
            }
            "view_image" -> {
                require(!id.isMioVideo()) { "视频请使用 video_overview 或 video_frame" }
                if (!args.has("maxSide")) ids += id
                else save(file.mioBitmap(side))
            }
            "image_analyze" -> return file.mioRegionImage(args.optJSONObject("region")).mioAnalyze(args)
            "crop_image", "edit_image" -> {
                val regions = args.optJSONArray("regions")?.objects().orEmpty()
                val source = when {
                    regions.isNotEmpty() -> mioSheet(regions.size, args.optInt("columns",2),side) { index ->
                        val region = regions[index]
                        val part = region.optional("id")?.let(workspace::mioFile) ?: file
                        part.mioRegionImage(region, side) to null
                    }
                    args.has("timeMs") -> file.mioAnimationFrame(args.getLong("timeMs")).let {
                        it.mioCrop(mioRegion(it.width,it.height,args.optJSONObject("region")))
                    }
                    else -> file.mioRegionImage(args.optJSONObject("region"))
                }
                val edited = workspace.mioEdit(source,args) ?: return result.put("status","identical")
                save(edited)
            }
            "video_info" -> return file.videoDetails().put("bytes",file.length())
            "edit_video" -> {
                require(id.isMioVideo())
                return result.put("videoId", transcodeMioVideo(context,workspace,file,args))
            }
            else -> {
                val overview = name == "video_overview"
                val animated = !id.isMioVideo()
                val duration = if (animated) file.mioAnimationDuration() else file.withMioVideo { it.mioInfo().getLong("durationMs") }
                val times = if (overview || name == "video_frames") mioSampleTimes(duration,args)
                    else listOf(args.optLong("timeMs",0).also { require(it in 0 until duration) { "目标时间应小于 $duration 毫秒" } })
                result.put("timesMs",JSONArray(times))
                suspend fun extract(frame: (Long) -> Bitmap) {
                    if (overview) {
                        save(mioSheet(times.size, ceil(sqrt(times.size.toDouble())).toInt(),side) { i ->
                            frame(times[i]) to "${times[i]} ms"
                        })
                    } else for (time in times) {
                        currentCoroutineContext().ensureActive()
                        val image = frame(time)
                        save(image.mioCrop(mioRegion(image.width,image.height,args.optJSONObject("region"))).mioResize(args))
                    }
                }
                if (animated) extract { file.mioAnimationFrame(it) }
                else file.withMioVideo { reader ->
                    val frameSide = if (args.has("region")) maxOf(4096,reader.mioInfo().getInt("width"),reader.mioInfo().getInt("height")) else if (overview) min(side,960) else side
                    extract { reader.mioFrame(it,frameSide) }
                }
            }
        }
        if (ids.size == 1) result.put("imageId", ids.single())
        result.put("imageIds",JSONArray(ids))
        if (view && vision) result.put(AI_IMAGE_REFS,JSONArray(ids)).put("imageSeen",true)
            .put("estimatedVisionTokens",ids.size * AI_IMAGE_TOKENS)
        else if (view) result.put("note","当前未开启视觉能力，只返回素材编号")
        return result
    }
}

/** 每次只保留一个源画面和最终拼图，时间标签不压在画面上。 */
private fun mioSheet(count: Int, columns: Int, side: Int, frame: (Int) -> Pair<Bitmap,String?>): Bitmap {
    require(count in 1..24)
    val cols = columns.coerceIn(1,count)
    val rows = (count+cols-1)/cols
    val edge = max(1,side/max(rows,cols))
    val target = Bitmap.createBitmap(cols*edge,rows*edge,Bitmap.Config.ARGB_8888)
    val canvas = Canvas(target)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE; textSize = edge*.054f }
    for (i in 0 until count) {
        val (bitmap,label) = frame(i)
        val left = (i%cols)*edge.toFloat()
        val top = (i/cols)*edge.toFloat()
        val area = RectF(left,top,left+edge,top+edge-(if (label != null) paint.textSize*1.5f else 0f))
        val matrix = Matrix().apply { setRectToRect(RectF(0f,0f,bitmap.width.toFloat(),bitmap.height.toFloat()),area,Matrix.ScaleToFit.CENTER) }
        canvas.drawBitmap(bitmap,matrix,paint)
        if (label != null) {
            paint.color = Color.BLACK
            canvas.drawRect(left,area.bottom,left+edge,top+edge,paint)
            paint.color = Color.WHITE
            canvas.drawText(label,left+4,top+edge-paint.textSize*.3f,paint)
        }
    }
    return target
}

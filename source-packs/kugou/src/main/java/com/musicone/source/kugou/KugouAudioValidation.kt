package com.musicone.source.kugou

import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs

internal data class KugouMediaInfo(
    val durationMs: Long,
    val mime: String,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
)

/** 酷狗拿到播放链接后，实际文件和时长仍可能不符（比如试听或降档），播放前先校验媒体头。 */
internal object KugouAudioValidation {
    private const val MEDIA_PROBE_TIMEOUT_MS = 5_000L
    private val probeExecutor = Executors.newCachedThreadPool { task ->
        Thread(task, "kugou-media-probe").apply { isDaemon = true }
    }
    private val cache = object : LinkedHashMap<String, KugouMediaInfo>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, KugouMediaInfo>?): Boolean = size > 128
    }

    private fun inspect(url: String, flacExpected: Boolean, headers: Map<String, String>): KugouMediaInfo? {
        val key = kugouMediaCacheKey(url, flacExpected)
        synchronized(cache) { cache[key] }?.let { return it }
        val header = if (flacExpected) readPackageFlacInfo(url, timeoutMs = 4_000, headers = headers)?.let {
            KugouMediaInfo(it.durationMs, "audio/flac", it.sampleRate, it.bitDepth)
        } else readKugouLossyInfo(url, headers)
        // 文件头解析不了的少数情况才交给系统解析，它会把整首读完
        val info = header ?: inspectWithMediaExtractor(url, headers) ?: return null
        synchronized(cache) { cache[key] = info }
        return info
    }

    private fun inspectWithMediaExtractor(url: String, headers: Map<String, String>): KugouMediaInfo? {
        val future = probeExecutor.submit(Callable<KugouMediaInfo?> {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(url, headers)
                (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/") && format.containsKey(MediaFormat.KEY_DURATION)) {
                        KugouMediaInfo(
                            durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1_000L,
                            mime = mime,
                            sampleRate = format.intValue(MediaFormat.KEY_SAMPLE_RATE),
                        )
                    } else null
                }
            } finally {
                runCatching { extractor.release() }
            }
        })
        return try {
            future.get(MEDIA_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            Log.w("KugouAudioValidation", "reason=MEDIA_PROBE_TIMEOUT")
            null
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            null
        } catch (_: Throwable) {
            future.cancel(true)
            null
        }
    }

    fun verify(url: String, track: MusicTrack, quality: AudioQuality, headers: Map<String, String> = emptyMap()): KugouMediaInfo? {
        val info = inspect(url, quality == AudioQuality.LOSSLESS || quality == AudioQuality.HI_RES, headers)
        if (info == null) {
            Log.w("KugouAudioValidation", "quality=${quality.name} reason=MEDIA_PROBE")
            return null
        }
        val valid = kugouMediaMatches(info, track.durationMs, quality)
        // 日志只打歌曲 ID 和音频规格，不输出签名 URL 和账号信息
        Log.d(
            "KugouAudioValidation",
            "track=${track.id} expected=${track.durationMs} actual=${info.durationMs} " +
                "mime=${info.mime} sampleRate=${info.sampleRate} bitDepth=${info.bitDepth} valid=$valid",
        )
        return info.takeIf { valid }
    }
}

/**
 * 播放地址每次换票都会换签名和时间戳，按整条 URL 缓存几乎不命中；
 * 酷狗 CDN 路径里带文件 hash，同一文件按 hash 复用，路径里没有 hash 时退回去掉查询串的路径。
 */
internal fun kugouMediaCacheKey(url: String, flacExpected: Boolean): String {
    val path = url.substringBefore('?')
    val hash = KUGOU_FILE_HASH.findAll(path).lastOrNull()?.value?.lowercase()
    return "$flacExpected|${hash ?: path}"
}

private val KUGOU_FILE_HASH = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])")

private fun MediaFormat.intValue(key: String): Int =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(0) else 0

internal fun kugouMediaDurationMatches(actualMs: Long, expectedMs: Long, mime: String = ""): Boolean {
    if (expectedMs <= 0L || actualMs <= 0L) return false
    val normalizedMime = mime.lowercase()
    val isOggContainer = normalizedMime == "audio/ogg" ||
        normalizedMime == "audio/vorbis" ||
        normalizedMime == "audio/opus"
    if (isOggContainer) {
        // Android OggExtractor 解析远程 HTTP OGG/Vorbis 流时不会读到文件尾，估算时长常见偏小 3%~12%；
        // 仍严格拦截典型 30s/60s 试听片段（实际时长 ≤65s 且预期 ≥90s），其余放宽至 -18% / +10%。
        if (expectedMs >= 90_000L && actualMs <= 65_000L) return false
        val lowerTolerance = maxOf(5_000L, expectedMs * 18L / 100L)
        val upperTolerance = maxOf(5_000L, expectedMs / 10L)
        return actualMs in (expectedMs - lowerTolerance)..(expectedMs + upperTolerance)
    }
    return abs(actualMs - expectedMs) <= maxOf(2_500L, expectedMs / 40L)
}

internal fun kugouMediaMatches(info: KugouMediaInfo, expectedDurationMs: Long, quality: AudioQuality): Boolean {
    val mime = info.mime.lowercase()
    val formatMatches = when (quality) {
        AudioQuality.LOSSLESS, AudioQuality.HI_RES -> mime == "audio/flac"
        // Android MediaExtractor 解析概念版 OGG 音频时返回 audio/vorbis 或 audio/opus，必须一并放行。
        AudioQuality.STANDARD, AudioQuality.HIGHER, AudioQuality.EXHIGH ->
            mime == "audio/mpeg" || mime == "audio/ogg" || mime == "audio/vorbis" || mime == "audio/opus"
        AudioQuality.DOLBY -> false
    }
    return formatMatches && kugouMediaDurationMatches(info.durationMs, expectedDurationMs, mime) &&
        (quality != AudioQuality.HI_RES || info.bitDepth > 16)
}

internal fun kugouPlaybackQuality(
    responseHash: String,
    playUrl: String,
    format: String,
    bitRate: Int,
    track: MusicTrack,
): AudioQuality? {
    val normalizedHash = responseHash.trim().lowercase()
    val normalizedUrl = playUrl.substringBefore('?').lowercase()
    val byHash = track.qualityIds.entries.firstOrNull { (_, hash) ->
        val value = hash.lowercase()
        value.isNotBlank() && (normalizedHash == value || normalizedUrl.contains(value))
    }?.key
    if (byHash != null) return byHash
    val extension = format.trim().lowercase().removePrefix("audio/")
        .ifBlank { normalizedUrl.substringAfterLast('.', "") }
    return when {
        extension.contains("flac") -> AudioQuality.LOSSLESS
        extension.contains("mp3") || extension.contains("mpeg") ||
            extension.contains("ogg") || extension.contains("vorbis") || extension.contains("opus") ->
            if (bitRate >= 256_000 || bitRate in 256..999) AudioQuality.EXHIGH else AudioQuality.STANDARD
        else -> null
    }
}


package com.musicone.source.kugou

import java.net.HttpURLConnection
import java.net.URI

/**
 * 只用 Range 读文件头尾几十 KB 算 OGG / MP3 的真实时长和采样率。
 * 系统 MediaExtractor 解析远程 OGG/MP3 会把整首读到末尾（NuCachedSource2 caching reached eos），
 * 且 OGG 时长估算常偏差 3%～12%，既费流量内存又会误判；解析失败时调用方再退回 MediaExtractor。
 */
internal fun readKugouLossyInfo(url: String, headers: Map<String, String>, timeoutMs: Int = 4_000): KugouMediaInfo? {
    val head = readKugouRange(url, headers, 0, HEAD_BYTES, timeoutMs) ?: return null
    if (head.start != 0L) return null
    return if (head.bytes.startsWith(OGG_MAGIC)) {
        // 不知道总长度又没读完时找不到真正的末页，交给调用方退回系统解析
        if (head.total <= 0 && head.bytes.size >= HEAD_BYTES) return null
        val tail = if (head.total > 0 && head.total > head.bytes.size) {
            val from = maxOf(0L, head.total - TAIL_BYTES)
            readKugouRange(url, headers, from, TAIL_BYTES, timeoutMs)?.takeIf { it.start == from }?.bytes ?: return null
        } else head.bytes
        kugouOggInfo(head.bytes, tail)
    } else {
        val tagEnd = id3v2Length(head.bytes)
        // 带大封面的 ID3 标签可能超出首段，按标签结束位置再读一小段帧头
        val frames = if (tagEnd + 4_096 > head.bytes.size) {
            if (head.total in 1..tagEnd) return null
            readKugouRange(url, headers, tagEnd.toLong(), FRAME_BYTES, timeoutMs)?.takeIf { it.start == tagEnd.toLong() }?.bytes ?: return null
        } else head.bytes.copyOfRange(tagEnd, head.bytes.size)
        kugouMp3Info(frames, audioBytes = if (head.total > 0) head.total - tagEnd else -1)
    }
}

internal class KugouRangeBytes(val bytes: ByteArray, val start: Long, val total: Long)

/** 读 [start] 起最多 [limit] 字节；服务器不支持 Range 时只读开头 [limit] 字节，start 记为 0。 */
internal fun readKugouRange(url: String, headers: Map<String, String>, start: Long, limit: Int, timeoutMs: Int): KugouRangeBytes? =
    runCatchingCancellable {
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.setRequestProperty("Range", "bytes=$start-${start + limit - 1}")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val status = connection.responseCode
            if (status !in 200..299) return@runCatchingCancellable null
            val contentRange = connection.getHeaderField("Content-Range").orEmpty()
            val actualStart = if (status == 206) contentRange.substringAfter("bytes ", "").substringBefore('-').trim().toLongOrNull() ?: start else 0L
            val total = if (status == 206) contentRange.substringAfterLast('/', "").trim().toLongOrNull() ?: -1L
                else connection.contentLengthLong
            val buffer = ByteArray(limit)
            var count = 0
            connection.inputStream.use { stream ->
                while (count < limit) {
                    val read = stream.read(buffer, count, limit - count)
                    if (read < 0) break
                    count += read
                }
            }
            KugouRangeBytes(buffer.copyOf(count), actualStart, total)
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

/** OGG：首页取 Vorbis/Opus 识别头，尾部取同一码流最后一个有效 granule 位置换算时长。 */
internal fun kugouOggInfo(head: ByteArray, tail: ByteArray): KugouMediaInfo? {
    if (head.size < 28 || !head.startsWith(OGG_MAGIC)) return null
    val serial = head.le32(14)
    val segments = head[26].toInt() and 0xff
    val packet = 27 + segments
    if (packet + 19 > head.size) return null
    val (mime, rate, preSkip) = when {
        head[packet].toInt() == 1 && head.matches(packet + 1, "vorbis") -> Triple("audio/vorbis", head.le32(packet + 12), 0L)
        head.matches(packet, "OpusHead") -> Triple("audio/opus", 48_000L, head.le16(packet + 10))
        else -> return null
    }
    if (rate <= 0) return null
    var index = tail.size - 27
    while (index >= 0) {
        if (tail.startsWith(OGG_MAGIC, index) && tail[index + 4].toInt() == 0 && tail.le32(index + 14) == serial) {
            val granule = tail.le64(index + 6)
            if (granule > 0) {
                val samples = granule - preSkip
                return if (samples > 0) KugouMediaInfo(samples * 1_000 / rate, mime, rate.toInt()) else null
            }
        }
        index--
    }
    return null
}

/** MP3：找首个 Layer III 帧，优先用 Xing/Info、VBRI 里的总帧数，否则按恒定码率和文件大小折算。 */
internal fun kugouMp3Info(frames: ByteArray, audioBytes: Long): KugouMediaInfo? {
    val limit = minOf(frames.size - 4, 8_192)
    for (offset in 0 until maxOf(0, limit)) {
        val header = mp3Header(frames, offset) ?: continue
        // 下一帧也要对得上，避免把数据里偶然的 0xFFE 当成帧头
        val next = offset + header.length
        if (next + 4 <= frames.size && mp3Header(frames, next) == null) continue
        val xing = offset + 4 + header.sideInfo
        val totalFrames = when {
            frames.matches(xing, "Xing") || frames.matches(xing, "Info") ->
                if (frames.size >= xing + 12 && frames.be32(xing + 4) and 1L != 0L) frames.be32(xing + 8) else null
            frames.matches(offset + 36, "VBRI") && frames.size >= offset + 36 + 18 -> frames.be32(offset + 36 + 14)
            else -> null
        }
        val durationMs = when {
            totalFrames != null && totalFrames > 0 -> totalFrames * header.samplesPerFrame * 1_000 / header.sampleRate
            audioBytes > offset -> (audioBytes - offset) * 8 / header.bitRateKbps
            else -> return null
        }
        return KugouMediaInfo(durationMs, "audio/mpeg", header.sampleRate)
    }
    return null
}

private class Mp3Header(val length: Int, val sideInfo: Int, val samplesPerFrame: Int, val sampleRate: Int, val bitRateKbps: Int)

private fun mp3Header(bytes: ByteArray, offset: Int): Mp3Header? {
    if (offset < 0 || offset + 4 > bytes.size) return null
    val b1 = bytes[offset + 1].toInt() and 0xff
    val b2 = bytes[offset + 2].toInt() and 0xff
    val b3 = bytes[offset + 3].toInt() and 0xff
    if (bytes[offset].toInt() and 0xff != 0xff || b1 and 0xe0 != 0xe0) return null
    val version = (b1 shr 3) and 3
    if (version == 1 || (b1 shr 1) and 3 != 1) return null
    val bitrateIndex = b2 shr 4
    val rateIndex = (b2 shr 2) and 3
    if (bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3) return null
    val mpeg1 = version == 3
    val bitRate = (if (mpeg1) MPEG1_L3_KBPS else MPEG2_L3_KBPS)[bitrateIndex]
    val sampleRate = MP3_RATES[rateIndex] shr when (version) { 3 -> 0; 2 -> 1; else -> 2 }
    val mono = b3 shr 6 == 3
    val samples = if (mpeg1) 1_152 else 576
    val length = samples / 8 * bitRate * 1_000 / sampleRate + ((b2 shr 1) and 1)
    val sideInfo = if (mpeg1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
    return Mp3Header(length, sideInfo, samples, sampleRate, bitRate)
}

/** ID3v2 标签总长度（含可选尾标），没有标签时为 0。 */
internal fun id3v2Length(bytes: ByteArray): Int {
    if (bytes.size < 10 || !bytes.matches(0, "ID3")) return 0
    val size = (0 until 4).fold(0) { value, index -> (value shl 7) or (bytes[6 + index].toInt() and 0x7f) }
    return 10 + size + if (bytes[5].toInt() and 0x10 != 0) 10 else 0
}

private const val HEAD_BYTES = 65_536
private const val TAIL_BYTES = 65_536
private const val FRAME_BYTES = 16_384
private val OGG_MAGIC = "OggS".toByteArray(Charsets.US_ASCII)
private val MPEG1_L3_KBPS = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
private val MPEG2_L3_KBPS = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
private val MP3_RATES = intArrayOf(44_100, 48_000, 32_000)

private fun ByteArray.startsWith(prefix: ByteArray, at: Int = 0): Boolean =
    at >= 0 && at + prefix.size <= size && prefix.indices.all { this[at + it] == prefix[it] }
private fun ByteArray.matches(at: Int, text: String): Boolean = startsWith(text.toByteArray(Charsets.US_ASCII), at)
private fun ByteArray.le16(at: Int): Long = (this[at].toLong() and 0xff) or ((this[at + 1].toLong() and 0xff) shl 8)
private fun ByteArray.le32(at: Int): Long = (0 until 4).fold(0L) { value, index -> value or ((this[at + index].toLong() and 0xff) shl (8 * index)) }
private fun ByteArray.le64(at: Int): Long = (0 until 8).fold(0L) { value, index -> value or ((this[at + index].toLong() and 0xff) shl (8 * index)) }
private fun ByteArray.be32(at: Int): Long = (0 until 4).fold(0L) { value, index -> (value shl 8) or (this[at + index].toLong() and 0xff) }

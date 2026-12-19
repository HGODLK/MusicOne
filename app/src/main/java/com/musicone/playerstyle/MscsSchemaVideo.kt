package com.musicone.playerstyle

internal const val MSCS_MAX_VIDEO_BYTES = 64L * 1024 * 1024

internal fun String.isMscsVideo() = endsWith(".mp4", true) || endsWith(".webm", true)

internal fun MscsExtendedScope.video(path: String, label: String) {
    require(croissant && version == 2) { "$label 视频需要可颂 V2" }
    require(path.isMscsVideo()) { "$label 只支持包内 MP4 或 WebM" }
    if (path in checkedVideos) return
    val data = asset(path, label)
    require(data.size <= MSCS_MAX_VIDEO_BYTES) { "$label 视频超过 64 MB" }
    require(if (path.endsWith(".mp4", true)) data.mp4Video() else data.webmVideo()) {
        "$label 视频容器或视频轨无效：$path"
    }
    checkedVideos.add(path)
}

private fun ByteArray.uint(offset: Int, count: Int): Long {
    var n = 0L
    for (i in offset until offset + count) n = (n shl 8) or (this[i].toLong() and 255)
    return n
}

// 只走容器目录，跳过媒体数据，不把纯音频 MP4 当成视频。
private fun ByteArray.mp4Video(): Boolean {
    val boxes = listOf("moov", "trak", "mdia", "hdlr")
    fun find(start: Int, end: Int, level: Int): Boolean {
        var pos = start
        while (end - pos >= 8) {
            val length = uint(pos, 4)
            val header = if (length == 1L) 16 else 8
            if (end - pos < header) return false
            val bytes = when (length) {
                0L -> (end - pos).toLong()
                1L -> uint(pos + 8, 8)
                else -> length
            }
            if (bytes < header || bytes > end - pos) return false
            val next = pos + bytes.toInt()
            if (String(this, pos + 4, 4, Charsets.US_ASCII) == boxes[level]) {
                val payload = pos + header
                if (level == boxes.lastIndex) {
                    if (next - payload >= 12 && uint(payload + 8, 4) == 0x76696465L) return true
                } else if (find(payload, next, level + 1)) return true
            }
            pos = next
        }
        return false
    }
    return size >= 16 && uint(4, 4) == 0x66747970L && find(0, size, 0)
}

// WebM 的元素编号和长度都是变长整数，直播式封装的段长度可以未知。
private fun ByteArray.webmVideo(): Boolean {
    val path = longArrayOf(0x18538067, 0x1654ae6b, 0xae, 0x83)
    fun find(start: Int, end: Int, level: Int): Boolean {
        var pos = start
        while (pos < end) {
            val idBytes = (this[pos].toInt() and 255).countLeadingZeroBits() - 23
            if (idBytes !in 1..4 || end - pos <= idBytes) return false
            val id = uint(pos, idBytes)
            pos += idBytes
            val lenBytes = (this[pos].toInt() and 255).countLeadingZeroBits() - 23
            if (lenBytes !in 1..8 || end - pos < lenBytes) return false
            val mask = (1L shl (7 * lenBytes)) - 1
            val length = uint(pos, lenBytes) and mask
            pos += lenBytes
            if (length != mask && length > end - pos) return false
            val next = if (length == mask) end else pos + length.toInt()
            if (id == path[level]) {
                if (level == path.lastIndex) {
                    if (length in 1L..8L && uint(pos, length.toInt()) == 1L) return true
                } else if (find(pos, next, level + 1)) return true
            }
            pos = next
        }
        return false
    }
    return size >= 8 && uint(0, 4) == 0x1a45dfa3L && find(0, size, 0)
}

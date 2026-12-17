package com.musicone.playerstyle

/** 从图片文件头解析出的宽高信息。 */
internal data class MscsImageSize(val width: Int, val height: Int)

/**
 * 校验包内图片资源：只读取文件头获取尺寸，不真正解码像素，避免解压炸弹或超大图造成内存峰值。
 * 同时限制文件字节数、单边尺寸与总像素数。
 */
internal fun validateMscsImage(bytes: ByteArray, label: String) {
    require(bytes.isNotEmpty()) { "$label 为空" }
    require(bytes.size <= MSCS_MAX_IMAGE_BYTES) { "$label 超过 ${MSCS_MAX_IMAGE_BYTES} 字节上限" }
    val size = readMscsImageSize(bytes)
        ?: throw IllegalArgumentException("$label 不是受支持的图片或文件头损坏")
    require(size.width in 1..MSCS_MAX_IMAGE_DIMENSION) {
        "$label 宽度 ${size.width} 超过上限 ${MSCS_MAX_IMAGE_DIMENSION}"
    }
    require(size.height in 1..MSCS_MAX_IMAGE_DIMENSION) {
        "$label 高度 ${size.height} 超过上限 ${MSCS_MAX_IMAGE_DIMENSION}"
    }
    require(size.width.toLong() * size.height.toLong() <= MSCS_MAX_IMAGE_PIXELS) {
        "$label 像素总数超过上限 ${MSCS_MAX_IMAGE_PIXELS}"
    }
}

/** 支持 PNG/JPEG/GIF/WebP/BMP 常见文件头；无法识别或文件头不完整时返回 null。 */
internal fun readMscsImageSize(bytes: ByteArray): MscsImageSize? {
    return readPngSize(bytes)
        ?: readJpegSize(bytes)
        ?: readGifSize(bytes)
        ?: readWebpSize(bytes)
        ?: readBmpSize(bytes)
}

private fun readPngSize(bytes: ByteArray): MscsImageSize? {
    if (bytes.size < 24) return null
    if (bytes.u8(0) != 0x89 || bytes.u8(1) != 0x50 || bytes.u8(2) != 0x4E || bytes.u8(3) != 0x47 ||
        bytes.u8(4) != 0x0D || bytes.u8(5) != 0x0A || bytes.u8(6) != 0x1A || bytes.u8(7) != 0x0A
    ) return null
    if (bytes.ascii(12, 4) != "IHDR") return null
    val width = bytes.u32be(16)
    val height = bytes.u32be(20)
    if (width <= 0 || height <= 0 || width > Int.MAX_VALUE || height > Int.MAX_VALUE) return null
    return MscsImageSize(width.toInt(), height.toInt())
}

private val MSCS_JPEG_SOF_MARKERS = setOf(
    0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7,
    0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
)

private fun readJpegSize(bytes: ByteArray): MscsImageSize? {
    if (bytes.size < 4 || bytes.u8(0) != 0xFF || bytes.u8(1) != 0xD8) return null
    var index = 2
    while (index + 4 <= bytes.size) {
        if (bytes.u8(index) != 0xFF) return null
        var markerIndex = index + 1
        while (markerIndex < bytes.size && bytes.u8(markerIndex) == 0xFF) markerIndex++
        if (markerIndex >= bytes.size) return null
        val marker = bytes.u8(markerIndex)
        index = markerIndex + 1
        if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
        if (marker == 0xD9 || marker == 0xDA) return null
        if (index + 2 > bytes.size) return null
        val length = bytes.u16be(index)
        if (length < 2) return null
        val payload = index + 2
        if (marker in MSCS_JPEG_SOF_MARKERS) {
            // SOF 段载荷：精度(1) + 高度(2) + 宽度(2)
            if (payload + 5 > bytes.size) return null
            val height = bytes.u16be(payload + 1)
            val width = bytes.u16be(payload + 3)
            if (width <= 0 || height <= 0) return null
            return MscsImageSize(width, height)
        }
        if (payload > bytes.size || index + length > bytes.size) return null
        index += length
    }
    return null
}

private fun readGifSize(bytes: ByteArray): MscsImageSize? {
    if (bytes.size < 10) return null
    val header = bytes.ascii(0, 6)
    if (header != "GIF87a" && header != "GIF89a") return null
    val width = bytes.u16le(6)
    val height = bytes.u16le(8)
    if (width <= 0 || height <= 0) return null
    return MscsImageSize(width, height)
}

private fun readWebpSize(bytes: ByteArray): MscsImageSize? {
    if (bytes.size < 16) return null
    if (bytes.ascii(0, 4) != "RIFF" || bytes.ascii(8, 4) != "WEBP") return null
    return when (bytes.ascii(12, 4)) {
        "VP8 " -> {
            if (bytes.size < 30) return null
            if (bytes.u8(23) != 0x9D || bytes.u8(24) != 0x01 || bytes.u8(25) != 0x2A) return null
            val width = bytes.u16le(26) and 0x3FFF
            val height = bytes.u16le(28) and 0x3FFF
            if (width <= 0 || height <= 0) null else MscsImageSize(width, height)
        }
        "VP8L" -> {
            if (bytes.size < 25 || bytes.u8(20) != 0x2F) return null
            val bits = bytes.u32le(21)
            val width = (bits and 0x3FFFL).toInt() + 1
            val height = ((bits shr 14) and 0x3FFFL).toInt() + 1
            MscsImageSize(width, height)
        }
        "VP8X" -> {
            if (bytes.size < 30) return null
            val width = bytes.u24le(24) + 1
            val height = bytes.u24le(27) + 1
            if (width <= 0 || height <= 0) null else MscsImageSize(width, height)
        }
        else -> null
    }
}

private fun readBmpSize(bytes: ByteArray): MscsImageSize? {
    if (bytes.size < 26 || bytes.u8(0) != 0x42 || bytes.u8(1) != 0x4D) return null
    val dibSize = bytes.u32le(14)
    val width: Int
    val height: Int
    if (dibSize == 12L) {
        width = bytes.u16le(18)
        height = bytes.u16le(20)
    } else if (dibSize >= 40L) {
        width = bytes.i32le(18)
        val rawHeight = bytes.i32le(22)
        if (rawHeight == Int.MIN_VALUE) return null
        height = kotlin.math.abs(rawHeight)
    } else {
        return null
    }
    if (width <= 0 || height <= 0) return null
    return MscsImageSize(width, height)
}

private fun ByteArray.u8(index: Int): Int = this[index].toInt() and 0xFF

private fun ByteArray.u16le(index: Int): Int = u8(index) or (u8(index + 1) shl 8)

private fun ByteArray.u16be(index: Int): Int = (u8(index) shl 8) or u8(index + 1)

private fun ByteArray.u24le(index: Int): Int =
    u8(index) or (u8(index + 1) shl 8) or (u8(index + 2) shl 16)

private fun ByteArray.u32le(index: Int): Long =
    u8(index).toLong() or
        (u8(index + 1).toLong() shl 8) or
        (u8(index + 2).toLong() shl 16) or
        (u8(index + 3).toLong() shl 24)

private fun ByteArray.u32be(index: Int): Long =
    (u8(index).toLong() shl 24) or
        (u8(index + 1).toLong() shl 16) or
        (u8(index + 2).toLong() shl 8) or
        u8(index + 3).toLong()

private fun ByteArray.i32le(index: Int): Int = u16le(index) or (u16le(index + 2) shl 16)

private fun ByteArray.ascii(index: Int, length: Int): String {
    val builder = StringBuilder(length)
    for (offset in 0 until length) builder.append((u8(index + offset)).toChar())
    return builder.toString()
}
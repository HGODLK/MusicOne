package com.musicone.playerstyle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MscsSchemaImageTest {
    @Test fun pngHeaderSizeParsed() {
        val size = readMscsImageSize(pngBytes(320, 240))
        assertEquals(MscsImageSize(320, 240), size)
    }

    @Test fun jpegHeaderSizeParsed() {
        val bytes = ByteArray(20)
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        bytes[2] = 0xFF.toByte()
        bytes[3] = 0xC0.toByte()
        bytes[5] = 0x11
        bytes[6] = 0x08
        bytes[7] = 0x00
        bytes[8] = 0x64
        bytes[9] = 0x00
        bytes[10] = 0x32
        assertEquals(MscsImageSize(50, 100), readMscsImageSize(bytes))
    }

    @Test fun gifHeaderSizeParsed() {
        val bytes = ByteArray(10)
        "GIF89a".forEachIndexed { index, char -> bytes[index] = char.code.toByte() }
        bytes[6] = 0x2C
        bytes[7] = 0x01
        bytes[8] = 0xC8.toByte()
        bytes[9] = 0x00
        assertEquals(MscsImageSize(300, 200), readMscsImageSize(bytes))
    }

    @Test fun webpHeaderSizeParsed() {
        val bytes = ByteArray(30)
        "RIFF".forEachIndexed { index, char -> bytes[index] = char.code.toByte() }
        "WEBP".forEachIndexed { index, char -> bytes[8 + index] = char.code.toByte() }
        "VP8X".forEachIndexed { index, char -> bytes[12 + index] = char.code.toByte() }
        // 画布宽高使用 24 位小端，存储值为实际尺寸减一。
        val width = 640 - 1
        val height = 480 - 1
        bytes[24] = (width and 0xFF).toByte()
        bytes[25] = ((width shr 8) and 0xFF).toByte()
        bytes[26] = ((width shr 16) and 0xFF).toByte()
        bytes[27] = (height and 0xFF).toByte()
        bytes[28] = ((height shr 8) and 0xFF).toByte()
        bytes[29] = ((height shr 16) and 0xFF).toByte()
        assertEquals(MscsImageSize(640, 480), readMscsImageSize(bytes))
    }

    @Test fun bmpHeaderSizeParsed() {
        val bytes = ByteArray(26)
        bytes[0] = 'B'.code.toByte()
        bytes[1] = 'M'.code.toByte()
        bytes[14] = 40
        bytes[18] = 0xC8.toByte()
        bytes[19] = 0x00
        bytes[22] = 0x64
        bytes[23] = 0x00
        assertEquals(MscsImageSize(200, 100), readMscsImageSize(bytes))
    }

    @Test fun unknownOrTruncatedImageRejected() {
        assertNull(readMscsImageSize(ByteArray(0)))
        assertNull(readMscsImageSize("hello world".toByteArray(Charsets.UTF_8)))
        assertNull(readMscsImageSize(pngBytes(100, 100).copyOf(20)))
    }

    @Test fun imageLimitsEnforced() {
        validateMscsImage(pngBytes(100, 100), "测试图片")
        validateMscsImage(pngBytes(MSCS_MAX_IMAGE_DIMENSION, MSCS_MAX_IMAGE_DIMENSION), "测试图片")

        assertThrows(IllegalArgumentException::class.java) {
            validateMscsImage(ByteArray(0), "测试图片")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMscsImage(ByteArray(MSCS_MAX_IMAGE_BYTES + 1), "测试图片")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMscsImage(pngBytes(MSCS_MAX_IMAGE_DIMENSION + 1, 100), "测试图片")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMscsImage(pngBytes(100, MSCS_MAX_IMAGE_DIMENSION + 1), "测试图片")
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateMscsImage("not-an-image".toByteArray(Charsets.UTF_8), "测试图片")
        }
    }
}

/** 生成只含 PNG 签名与 IHDR 头部的最小测试数据，校验只读取文件头而不解码像素。 */
internal fun pngBytes(width: Int, height: Int): ByteArray {
    val bytes = ByteArray(33)
    bytes[0] = 0x89.toByte()
    bytes[1] = 0x50
    bytes[2] = 0x4E
    bytes[3] = 0x47
    bytes[4] = 0x0D
    bytes[5] = 0x0A
    bytes[6] = 0x1A
    bytes[7] = 0x0A
    bytes[8] = 0x00
    bytes[9] = 0x00
    bytes[10] = 0x00
    bytes[11] = 0x0D
    "IHDR".forEachIndexed { index, char -> bytes[12 + index] = char.code.toByte() }
    putIntBe(bytes, 16, width)
    putIntBe(bytes, 20, height)
    bytes[24] = 8
    bytes[25] = 6
    return bytes
}

private fun putIntBe(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = ((value shr 24) and 0xFF).toByte()
    bytes[offset + 1] = ((value shr 16) and 0xFF).toByte()
    bytes[offset + 2] = ((value shr 8) and 0xFF).toByte()
    bytes[offset + 3] = (value and 0xFF).toByte()
}
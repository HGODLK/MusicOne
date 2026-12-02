package com.musicone.source.kugou

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class KugouLossyHeaderTest {
    private fun le(value: Long, bytes: Int) = ByteArray(bytes) { ((value ushr (8 * it)) and 0xff).toByte() }
    private fun be(value: Long, bytes: Int) = ByteArray(bytes) { ((value ushr (8 * (bytes - 1 - it))) and 0xff).toByte() }

    private fun oggPage(granule: Long, serial: Long, data: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write("OggS".toByteArray()); write(0); write(0)
        write(le(granule, 8)); write(le(serial, 4)); write(le(0, 4)); write(le(0, 4))
        write(1); write(data.size); write(data)
    }.toByteArray()

    private fun vorbisIdentification(rate: Long) = ByteArrayOutputStream().apply {
        write(1); write("vorbis".toByteArray()); write(le(0, 4)); write(2); write(le(rate, 4)); write(ByteArray(13))
    }.toByteArray()

    @Test fun vorbisDurationComesFromTheLastPageOfTheSameStream() {
        val head = oggPage(0, 7, vorbisIdentification(44_100))
        // 尾段里混一个别的码流页和一个 granule=-1 的页，都不能当成末页
        val tail = oggPage(44_100L * 200, 7, ByteArray(40)) + oggPage(44_100L * 999, 9, ByteArray(40)) + oggPage(-1, 7, ByteArray(40))
        val info = kugouOggInfo(head, tail)!!
        assertEquals("audio/vorbis", info.mime)
        assertEquals(44_100, info.sampleRate)
        assertEquals(200_000, info.durationMs)
    }

    @Test fun opusDurationSubtractsPreSkipAndUsesFortyEightKilohertz() {
        val opusHead = ByteArrayOutputStream().apply {
            write("OpusHead".toByteArray()); write(1); write(2); write(le(312, 2)); write(le(44_100, 4)); write(le(0, 2)); write(0)
        }.toByteArray()
        val info = kugouOggInfo(oggPage(0, 3, opusHead), oggPage(48_000L * 30 + 312, 3, ByteArray(20)))!!
        assertEquals("audio/opus", info.mime)
        assertEquals(30_000, info.durationMs)
    }

    @Test fun unknownOggIdentificationIsLeftToTheSystemParser() {
        assertNull(kugouOggInfo(oggPage(0, 1, ByteArray(30)), oggPage(1_000, 1, ByteArray(10))))
    }

    private fun mp3Frame(xingFrames: Long? = null): ByteArray = ByteArray(417).also { frame ->
        // MPEG1 Layer III、128kbps、44.1kHz、立体声，一帧 417 字节
        frame[0] = 0xff.toByte(); frame[1] = 0xfb.toByte(); frame[2] = 0x90.toByte(); frame[3] = 0
        xingFrames?.let { count ->
            "Xing".toByteArray().copyInto(frame, 36)
            be(1, 4).copyInto(frame, 40)
            be(count, 4).copyInto(frame, 44)
        }
    }

    @Test fun mp3WithXingHeaderUsesTheFrameCount() {
        val info = kugouMp3Info(mp3Frame(xingFrames = 10_000) + mp3Frame(), audioBytes = -1)!!
        assertEquals("audio/mpeg", info.mime)
        assertEquals(44_100, info.sampleRate)
        assertEquals(10_000L * 1_152 * 1_000 / 44_100, info.durationMs)
    }

    @Test fun constantBitrateMp3UsesFileSizeAndSkipsLeadingGarbage() {
        val frames = byteArrayOf(0xff.toByte(), 0x00, 0x12) + mp3Frame() + mp3Frame()
        val info = kugouMp3Info(frames, audioBytes = 3 + 417L * 1_000)!!
        assertEquals(417L * 1_000 * 8 / 128, info.durationMs)
        // 不知道文件总长又没有 Xing 时算不出时长
        assertNull(kugouMp3Info(mp3Frame() + mp3Frame(), audioBytes = -1))
    }

    @Test fun id3TagLengthIsSyncSafe() {
        val tag = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 2, 1)
        assertEquals(10 + 257, id3v2Length(tag))
        assertEquals(0, id3v2Length(mp3Frame()))
    }

    @Test fun mediaCacheKeyIgnoresSignatureAndTimestamp() {
        val hash = "0123456789abcdef0123456789ABCDEF"
        val first = "https://sharefs.kugou.com/202611301323/aaaa1111bbbb2222cccc3333dddd4444/v3/$hash/yp/full/a.flac?x=1"
        val second = "https://sharefs.kugou.com/202611301405/ffff1111bbbb2222cccc3333dddd9999/v3/$hash/yp/full/a.flac?x=2"
        assertEquals(kugouMediaCacheKey(first, true), kugouMediaCacheKey(second, true))
        assertNotEquals(kugouMediaCacheKey(first, true), kugouMediaCacheKey(first, false))
    }
}

package com.musicone

import android.media.AudioDeviceInfo
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

/** 音效：滤波器设计精度、透传保持 Bit-Perfect、交叉无跳变、平衡与单声道、输出层续交、导入解析与设备判定。 */
@OptIn(UnstableApi::class)
class AudioEffectDspTest {
    @After fun restore() = AudioEffectRuntime.publish(AudioEffectConfig.DEFAULT)

    @Test fun matchedBiquadsFollowTheAnalogPrototype() {
        val failures = ArrayList<String>()
        for (fs in intArrayOf(44_100, 48_000, 96_000)) for (shape in BiquadShape.entries) {
            for (f0 in doubleArrayOf(31.0, 250.0, 1000.0, 4000.0, 16000.0)) for (gain in doubleArrayOf(-12.0, -6.0, 6.0, 12.0)) {
                for (q in doubleArrayOf(0.7, 1.41, 4.0)) {
                    // 搁架高 Q 会谐振过冲，实际不用（AutoEQ 搁架多为 0.7）
                    if (q > 2 && (shape == BiquadShape.LOW_SHELF || shape == BiquadShape.HIGH_SHELF)) continue
                    val c = BiquadDesign.design(shape, f0, gain, q, fs)
                    // 稳定：两个极点都在单位圆内
                    assertTrue("$shape $f0 $fs 不稳定", c.a2 < 1 && abs(c.a1) < 1 + c.a2)
                    var hz = 20.0
                    while (hz < fs * 0.4) {
                        val digital = 10 * log10(c.magnitudeSquared(2 * PI * hz / fs))
                        val analog = 10 * log10(BiquadDesign.analogMagnitudeSquared(shape, f0, gain, q, hz))
                        // 中心频率贴近 Nyquist 的宽滤波器（走双线性），原型在 Nyquist 以上的部分无法表示，裙边放宽到 2dB；
                        // 低通高通在 -12dB 以下的阻带只要求大致吻合
                        val nearNyquist = f0 > fs * 0.3
                        val tolerance = when {
                            shape == BiquadShape.LOW_PASS || shape == BiquadShape.HIGH_PASS -> if (analog < -12) 4.0 else 1.5
                            hz < fs * 0.25 -> if (nearNyquist) 2.0 else if (shape == BiquadShape.PEAKING) 0.6 else 1.5
                            else -> if (nearNyquist) 3.5 else 2.0
                        }
                        // 阻带深处只要求同样压得够低
                        val ok = if (analog < -30) digital < -24 else abs(analog - digital) <= tolerance
                        if (!ok) {
                            failures += "$shape f0=$f0 g=$gain q=$q fs=$fs @${hz.toInt()}Hz 原型 %.2f 实际 %.2f".format(analog, digital)
                        }
                        hz *= 1.25
                    }
                }
            }
        }
        assertTrue(failures.take(30).joinToString("\n", prefix = "${failures.size} 处超差\n"), failures.isEmpty())
    }

    @Test fun zeroGainPeakingIsAnIdentity() {
        val c = BiquadDesign.design(BiquadShape.PEAKING, 1000.0, 0.0, 1.41, 48_000)
        assertEquals(1.0, c.b0, 1e-9); assertEquals(c.a1, c.b1, 1e-9); assertEquals(c.a2, c.b2, 1e-9)
    }

    @Test fun neutralSettingsBuildNoPlan() {
        assertNull(buildAudioEffectPlan(AudioEffectConfig.DEFAULT, 48_000, 2))
        // 开了均衡但全平、前置 0dB：仍是透传
        assertNull(buildAudioEffectPlan(AudioEffectConfig(enabled = true), 48_000, 2))
        // 关掉均衡时参数保留但不生效
        assertNull(buildAudioEffectPlan(AudioEffectConfig(enabled = false, graphicGains = List(10) { 6.0 }), 48_000, 2))
        // 分频平衡开关关闭时保留数值但不生效
        assertNull(buildAudioEffectPlan(AudioEffectConfig(bandBalance = List(10) { 3.0 }), 48_000, 2))
        assertNotNull(buildAudioEffectPlan(AudioEffectConfig(mono = true), 48_000, 2))
        // 单声道源没有左右可调
        assertNull(buildAudioEffectPlan(AudioEffectConfig(mono = true, balance = .5), 48_000, 1))
    }

    @Test fun boostIsCompensatedByAutomaticHeadroom() {
        val plan = buildAudioEffectPlan(AudioEffectConfig(enabled = true, graphicGains = List(10) { if (it == 0) 6.0 else 0.0 }), 48_000, 2)!!
        assertTrue(plan.autoHeadroomDb in 5.5..6.5)
        assertEquals(10.0.pow(-plan.autoHeadroomDb / 20), plan.gains[0], 1e-9)
        assertFalse(plan.limiter)
        val manual = buildAudioEffectPlan(AudioEffectConfig(enabled = true, preampDb = 3.0), 48_000, 2)!!
        assertTrue("正值前置增益由软限幅兜底", manual.limiter)
        val unprotected = buildAudioEffectPlan(AudioEffectConfig(enabled = true, clipProtection = false,
            graphicGains = List(10) { if (it == 0) 6.0 else 0.0 }), 48_000, 2)!!
        assertEquals(0.0, unprotected.autoHeadroomDb, 0.0)
    }

    private fun Double.pow(x: Double) = Math.pow(this, x)

    // ---------- 输出层 ----------

    private val s16 = AutoMixPcmFormat(48_000, 2, C.ENCODING_PCM_16BIT)
    private val fFloat = AutoMixPcmFormat(48_000, 2, C.ENCODING_PCM_FLOAT)

    private fun format(f: AutoMixPcmFormat, mime: String = MimeTypes.AUDIO_RAW, label: String? = null): Format =
        Format.Builder().setSampleMimeType(mime).setSampleRate(f.sampleRate).setChannelCount(f.channels)
            .setPcmEncoding(f.encoding).setLabel(label).build()

    private fun sine(frames: Int, start: Int = 0, hz: Double = 440.0, amp: Float = .5f): (Int) -> Float =
        { i -> (amp * sin(2 * PI * hz * (start + i) / 48_000)).toFloat() }

    @Test fun neutralOutputPassesTheOriginalBufferUntouched() {
        val inner = RecordingAudioSink(s16)
        val sink = AudioEffectAudioSink(inner.sink)
        sink.configure(format(s16), 0, null)
        val buffer = autoMixPcmBuffer(s16, 256, sine(256))
        assertTrue(sink.handleBuffer(buffer, 0L, 1))
        assertSame("中性时把原缓冲原样交下去", buffer, inner.buffers.single())
    }

    @Test fun switchingOnAndOffCrossfadesThenReturnsToBitPerfect() {
        val inner = RecordingAudioSink(fFloat)
        val sink = AudioEffectAudioSink(inner.sink)
        sink.configure(format(fFloat), 0, null)
        var frame = 0
        fun feed(frames: Int = 480): ByteBuffer = autoMixPcmBuffer(fFloat, frames, sine(frames, frame)).also {
            assertTrue(sink.handleBuffer(it, 0L, 1)); frame += frames
        }
        feed()
        AudioEffectRuntime.publish(AudioEffectConfig(balance = 1.0))
        repeat(4) { feed() }
        // 交叉结束后左声道完全静音（全右）
        val lastLeft = (inner.frames - 480 until inner.frames).maxOf { abs(inner.left(it)) }
        assertEquals(0f, lastLeft, 1e-6f)
        AudioEffectRuntime.publish(AudioEffectConfig.DEFAULT)
        repeat(3) { feed() }
        val buffer = feed()
        assertSame("交叉回中性后恢复原样透传", buffer, inner.buffers.last())
        // 整个过程相邻样本无突跳（440Hz 0.5 振幅正弦每样本最大变化约 0.029）
        var maxStep = 0f
        for (i in 1 until inner.frames) maxStep = maxOf(maxStep, abs(inner.left(i) - inner.left(i - 1)))
        assertTrue("最大跳变 $maxStep", maxStep < 0.05f)
    }

    @Test fun monoMergesBeforeBalance() {
        val inner = RecordingAudioSink(fFloat)
        val sink = AudioEffectAudioSink(inner.sink)
        sink.configure(format(fFloat), 0, null)
        AudioEffectRuntime.publish(AudioEffectConfig(mono = true))
        val buffer = ByteBuffer.allocate(4800 * 8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4800) { buffer.putFloat(.4f); buffer.putFloat(0f) }
        buffer.flip()
        assertTrue(sink.handleBuffer(buffer, 0L, 1))
        val last = inner.frames - 1
        assertEquals(.2f, inner.samples[last * 2], 1e-6f)
        assertEquals(.2f, inner.samples[last * 2 + 1], 1e-6f)
    }

    @Test fun partiallyAcceptedOutputIsResumedWithTheSameInput() {
        val inner = RecordingAudioSink(fFloat)
        val sink = AudioEffectAudioSink(inner.sink)
        sink.configure(format(fFloat), 0, null)
        AudioEffectRuntime.publish(AudioEffectConfig(balance = -.5))
        inner.acceptBytes = 100 * fFloat.bytesPerFrame
        val buffer = autoMixPcmBuffer(fFloat, 256, sine(256))
        assertFalse(sink.handleBuffer(buffer, 0L, 1))
        assertFalse(sink.handleBuffer(buffer, 0L, 1))
        val handedDown = inner.buffers.last()
        assertNotSame(buffer, handedDown)
        assertTrue(sink.handleBuffer(buffer, 0L, 1))
        assertSame("续交同一块处理结果", handedDown, inner.buffers.last())
        assertFalse(buffer.hasRemaining())
        assertEquals(256, inner.frames)
    }

    @Test fun dolbyAndMultichannelAreLeftAlone() {
        AudioEffectRuntime.publish(AudioEffectConfig(mono = true))
        val inner = RecordingAudioSink(fFloat)
        val sink = AudioEffectAudioSink(inner.sink)
        sink.setSourceFormat(Format.Builder().setSampleMimeType("audio/eac3-joc").build())
        sink.configure(format(fFloat), 0, null)
        val buffer = autoMixPcmBuffer(fFloat, 64, sine(64))
        assertTrue(sink.handleBuffer(buffer, 0L, 1))
        assertSame(buffer, inner.buffers.single())
        assertFalse(AudioEffectRuntime.outputEligible.value)
        sink.setSourceFormat(null)
        sink.configure(format(fFloat), 0, null)
        assertTrue(AudioEffectRuntime.outputEligible.value)
    }

    @Test fun formatIsForwardedUnchanged() {
        val inner = RecordingAudioSink(fFloat)
        val sink = AudioEffectAudioSink(inner.sink)
        val original = format(AutoMixPcmFormat(96_000, 2, C.ENCODING_PCM_32BIT), label = "effective-depth:24")
        sink.configure(original, 0, null)
        assertSame(original, inner.configured.single())
    }

    @Test fun effective24BitInA32BitContainerKeepsTheLowByteClear() {
        val codec = AudioEffectPcmCodec()
        val out = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        codec.write(doubleArrayOf(.123456789, -.987654321, .5, -1.2), 4, C.ENCODING_PCM_32BIT, 24, out)
        out.flip()
        repeat(4) { assertEquals(0, out.getInt() and 0xff) }
    }

    // ---------- 导入与设备 ----------

    @Test fun parsesAutoEqParametricText() {
        val text = """
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 5.5 dB Q 0.70
            Filter 2: ON PK Fc 1873 Hz Gain -3.2 dB Q 1.41
            Filter 3: OFF HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
            Filter 4: ON PK Fc 300 Hz Gain 1.0 dB BW Oct 1.0
            Filter 5: ON XYZ Fc 300 Hz
        """.trimIndent()
        val result = EqualizerApoFormat.parse(text)!!
        assertEquals(EqualizerMode.PARAMETRIC, result.mode)
        assertEquals(-6.2, result.preampDb, 1e-9)
        assertEquals(4, result.parametricBands.size)
        assertEquals(1, result.skipped)
        assertEquals(ParametricFilterType.LOW_SHELF, result.parametricBands[0].type)
        assertFalse(result.parametricBands[2].enabled)
        assertEquals(1.414, result.parametricBands[3].q, 0.01)
        // 导出再导入一致
        val config = result.applyTo(AudioEffectConfig.DEFAULT)
        val again = EqualizerApoFormat.parse(EqualizerApoFormat.export(config))!!
        assertEquals(result.parametricBands.map { it.type to it.enabled }, again.parametricBands.map { it.type to it.enabled })
        assertEquals(-6.2, again.preampDb, 1e-9)
    }

    @Test fun graphicEqIsInterpolatedToTenBands() {
        val result = EqualizerApoFormat.parse("GraphicEQ: 20 4; 1000 0; 20000 -4")!!
        assertEquals(EqualizerMode.GRAPHIC, result.mode)
        assertEquals(0.0, result.graphicGains[5], 1e-9)
        assertTrue(result.graphicGains[0] > 3)
        assertTrue(result.graphicGains[9] < -3)
        assertNull(EqualizerApoFormat.parse("随便一段文字"))
    }

    @Test fun usbExclusiveWinsOverTheSpeakerRoute() {
        val speaker = AudioOutputCandidate(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone")
        val usb = UsbAudioOutputSnapshot(UsbAudioOutputRoute.DIRECT_UAC2, deviceName = "Fiio KA5")
        assertEquals("usb:fiio ka5", resolveAudioOutputDevice(usb, false, null, speaker, listOf(speaker)).key)
        assertEquals(AudioOutputDevice.WIRED, resolveAudioOutputDevice(UsbAudioOutputSnapshot(), true, null, speaker, listOf(speaker)))
        val bt = AudioOutputCandidate(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "WH-1000XM5")
        assertEquals("bt:wh-1000xm5", resolveAudioOutputDevice(UsbAudioOutputSnapshot(), false, null, null, listOf(speaker, bt)).key)
        assertEquals(AudioOutputDevice.SPEAKER, resolveAudioOutputDevice(UsbAudioOutputSnapshot(), false, null, null, listOf(speaker)))
    }
}

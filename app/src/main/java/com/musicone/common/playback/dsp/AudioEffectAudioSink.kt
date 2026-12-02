package com.musicone

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 音效输出层：插在自然过渡层之下、LG／USB／固定采样率层之上，一个位置覆盖全部 PCM 输出路径。
 * - configure／supportsFormat／getFormatSupport 原样转发，Format 一个字段都不改（LG 原生、USB 独占按它判断能否直通）。
 * - 全部中性时原样把原始缓冲交下去，不经浮点来回，保持 Bit-Perfect。
 * - 杜比（解码前的源格式）、多声道、非 PCM 不处理。
 * - 处理后的数据下层没吃完时返回 false，等渲染器拿同一块输入重试时续交，本层不在“已吃下”之后还压着数据，
 *   因此切格式、排空和位置查询都不用额外续交。
 */
@OptIn(UnstableApi::class)
internal class AudioEffectAudioSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val processor = AudioEffectProcessor()
    private val codec = AudioEffectPcmCodec()
    @Volatile private var dolbySource = false
    private var eligible = false
    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var bytesPerSample = 0
    private var effectiveBits = 32
    private var work = DoubleArray(0)
    private var transfer: ByteBuffer? = null
    /** 已处理、下层还没吃完的数据，与产生它的输入缓冲一一对应。 */
    private var heldOutput: ByteBuffer? = null
    private var heldInput: ByteBuffer? = null
    private var heldInputPosition = 0

    /** 解码前的源格式：杜比在这里识别（进到本层时已是 PCM）。 */
    fun setSourceFormat(format: Format?) {
        dolbySource = isDolbyAudioMime(format?.sampleMimeType)
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        dropHeld()
        encoding = inputFormat.pcmEncoding
        channels = inputFormat.channelCount
        bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        effectiveBits = if (encoding == C.ENCODING_PCM_32BIT) sourceAudioBitDepth(inputFormat).takeIf { it in 16..32 } ?: 32 else 32
        eligible = !dolbySource && inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW && bytesPerSample > 0 &&
            channels in 1..2 && inputFormat.sampleRate > 0
        AudioEffectRuntime.markOutputEligible(eligible)
        if (eligible) processor.configure(inputFormat.sampleRate, channels) else processor.reset()
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!eligible) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        heldOutput?.let { held ->
            if (heldInput === buffer && heldInputPosition == buffer.position()) {
                super.handleBuffer(held, presentationTimeUs, encodedAccessUnitCount)
                if (held.hasRemaining()) return false
                buffer.position(buffer.limit())
                dropHeld()
                return true
            }
            // 输入换了（冲刷后重新喂数据），旧的处理结果作废
            dropHeld()
        }
        processor.sync()
        if (processor.idle) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val frameBytes = bytesPerSample * channels
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val samples = frames * channels
        if (work.size < samples) work = DoubleArray(samples + samples / 4)
        codec.read(buffer, encoding, samples, work)
        processor.process(work, frames)
        val size = frames * frameBytes
        // 走到这里时上一块已被下层吃完，可以复用中转缓冲
        val out = transfer?.takeIf { it.capacity() >= size }
            ?: ByteBuffer.allocateDirect(size + size / 4).order(ByteOrder.nativeOrder()).also { transfer = it }
        out.clear()
        codec.write(work, samples, encoding, effectiveBits, out)
        out.flip()
        super.handleBuffer(out, presentationTimeUs, encodedAccessUnitCount)
        if (out.hasRemaining()) {
            heldOutput = out
            heldInput = buffer
            heldInputPosition = buffer.position()
            return false
        }
        buffer.position(buffer.limit())
        return true
    }

    override fun flush() {
        dropHeld()
        processor.flush()
        super.flush()
    }

    override fun reset() {
        dropHeld()
        processor.reset()
        eligible = false
        super.reset()
    }

    private fun dropHeld() {
        heldOutput = null
        heldInput = null
    }
}

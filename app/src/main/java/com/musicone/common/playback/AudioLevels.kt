package com.musicone

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

internal const val AUDIO_LEVEL_BANDS = 32

/** 每帧结果的排列：整体、低频、中频、高频，后面是各频段。 */
internal object AudioLevelIndex { const val LEVEL = 0; const val BASS = 1; const val MID = 2; const val TREBLE = 3; const val BANDS = 4 }
internal const val AUDIO_LEFT = AudioLevelIndex.BANDS + AUDIO_LEVEL_BANDS
internal const val AUDIO_RIGHT = AUDIO_LEFT + 1
internal const val AUDIO_PEAK = AUDIO_RIGHT + 1
internal const val AUDIO_BEAT = AUDIO_PEAK + 1
internal const val AUDIO_WAVE = AUDIO_BEAT + 1
internal const val AUDIO_LEVEL_VALUES = AUDIO_WAVE + 64

/**
 * 正在播放的声音强弱，供播放页律动读取。数据来自播放链路上的 PCM 副本，按输出位置对齐，不需要录音权限。
 * 没有页面读取时不做任何计算；杜比等编码直通拿不到 PCM，结果保持为零。
 */
internal object AudioLevels {
    @Volatile var stereo: StereoLevels? = null
    fun outputTimeUs(nowNanos: Long): Long? = synchronized(lock) {
        if (!playing || positionUs == C.TIME_UNSET) null
        else positionUs + ((nowNanos - positionNanos) / 1000).coerceIn(0L, 250_000L)
    }
    private const val CAPACITY = 384
    private val listeners = AtomicInteger()
    private val lock = Any()
    private val times = LongArray(CAPACITY)
    private val frames = FloatArray(CAPACITY * AUDIO_LEVEL_VALUES)
    private var head = 0
    private var count = 0
    private var positionUs = C.TIME_UNSET
    private var positionNanos = 0L
    private var playing = false

    val listening get() = listeners.get() > 0
    fun listen() { listeners.incrementAndGet() }
    fun release() { if (listeners.decrementAndGet() <= 0) clear() }

    fun clear() = synchronized(lock) { head = 0; count = 0; positionUs = C.TIME_UNSET }

    fun publish(timeUs: Long, values: FloatArray) = synchronized(lock) {
        times[head] = timeUs
        values.copyInto(frames, head * AUDIO_LEVEL_VALUES)
        head = (head + 1) % CAPACITY
        count = min(count + 1, CAPACITY)
    }

    fun clock(timeUs: Long, nowNanos: Long) = synchronized(lock) { positionUs = timeUs; positionNanos = nowNanos }
    fun transport(running: Boolean) = synchronized(lock) { playing = running }

    /** 取此刻正从扬声器出来的那一帧；还没播到、已暂停或没有数据时返回 false。 */
    fun read(nowNanos: Long, out: FloatArray): Boolean = synchronized(lock) {
        if (!playing || positionUs == C.TIME_UNSET || count == 0) return false
        // 输出位置约每 10 毫秒回报一次，中间按时间推算；回报停了就不再往前推。
        val now = positionUs + ((nowNanos - positionNanos) / 1000).coerceIn(0L, 250_000L)
        for (step in 1..count) {
            val index = (head - step + CAPACITY) % CAPACITY
            if (times[index] > now) continue
            if (now - times[index] > 400_000L) return false
            frames.copyInto(out, 0, index * AUDIO_LEVEL_VALUES, (index + 1) * AUDIO_LEVEL_VALUES)
            return true
        }
        false
    }
}

/** 夹在音效层与输出层之间，只在有人读取时旁听已经被下层收下的数据，缓冲内容与位置都不改动。 */
@OptIn(UnstableApi::class)
internal class AudioLevelsSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private val codec = AudioEffectPcmCodec()
    private val analyzer = AudioLevelsAnalyzer(AudioLevels::publish)
    private var encoding = C.ENCODING_INVALID
    private var frameBytes = 0
    private var channels = 0
    private var sampleRate = 0
    private var samples = DoubleArray(0)
    private var bufferTimeUs = C.TIME_UNSET
    private var bufferStart = 0

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        encoding = inputFormat.pcmEncoding
        channels = inputFormat.channelCount
        sampleRate = inputFormat.sampleRate
        val sampleBytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        frameBytes = if (inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW && channels in 1..8 && sampleRate > 0) sampleBytes * channels else 0
        bufferTimeUs = C.TIME_UNSET
        if (frameBytes > 0) analyzer.configure(sampleRate)
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (frameBytes == 0 || !AudioLevels.listening) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val start = buffer.position()
        // 下层一次没收完会带着同一个时间重试，时间只对应这块数据的开头。
        if (presentationTimeUs != bufferTimeUs || start < bufferStart) { bufferTimeUs = presentationTimeUs; bufferStart = start }
        val copy = buffer.duplicate().order(buffer.order())
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val frames = (buffer.position() - start) / frameBytes
        if (frames > 0) {
            copy.limit(start + frames * frameBytes)
            copy.position(start)
            val size = frames * channels
            if (samples.size < size) samples = DoubleArray(size + size / 4)
            codec.read(copy, encoding, size, samples)
            val firstUs = presentationTimeUs + (start - bufferStart) / frameBytes * 1_000_000L / sampleRate
            analyzer.accept(samples, frames, channels, firstUs)
            AudioLevels.stereo?.offer(samples, frames, channels, sampleRate, firstUs)
        }
        return handled
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = super.getCurrentPositionUs(sourceEnded).also {
        if (AudioLevels.listening && it != AudioSink.CURRENT_POSITION_NOT_SET) AudioLevels.clock(it, System.nanoTime())
    }

    override fun play() { AudioLevels.transport(true); super.play() }
    override fun pause() { AudioLevels.transport(false); super.pause() }
    override fun flush() { discard(); super.flush() }
    override fun reset() { discard(); AudioLevels.transport(false); super.reset() }

    private fun discard() {
        bufferTimeUs = C.TIME_UNSET
        analyzer.reset()
        AudioLevels.clear()
    }
}

/** 混成单声道后每 1024 点做一次 2048 点频谱；高采样率先合并到 48 kHz 左右再算。 */
internal class AudioLevelsAnalyzer(private val publish: (Long, FloatArray) -> Unit) {
    private val window = FloatArray(SIZE) { (.5 - .5 * cos(2.0 * Math.PI * it / (SIZE - 1))).toFloat() }
    private val history = FloatArray(SIZE)
    private val real = FloatArray(SIZE)
    private val imaginary = FloatArray(SIZE)
    private val magnitude = FloatArray(SIZE / 2)
    private val values = FloatArray(AUDIO_LEVEL_VALUES)
    private val peaks = FloatArray(AUDIO_LEVEL_VALUES)
    private var merge = 1
    private var rate = 48_000f
    private var leftEnergy = 0.0
    private var rightEnergy = 0.0
    private var peak = 0f
    private var bassMean = 0f
    private var pending = 0f
    private var merged = 0
    private var filled = 0

    fun configure(sampleRate: Int) {
        merge = (sampleRate / 44_100).coerceAtLeast(1)
        rate = sampleRate.toFloat() / merge
        reset()
    }

    fun reset() { leftEnergy = 0.0; rightEnergy = 0.0; peak = 0f; bassMean = 0f; pending = 0f; merged = 0; filled = 0; history.fill(0f); peaks.fill(0f) }

    fun accept(samples: DoubleArray, frames: Int, channels: Int, timeUs: Long) {
        for (frame in 0 until frames) {
            var sum = 0.0
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            val left = samples[frame * channels]
            val right = if (channels > 1) samples[frame * channels + 1] else left
            leftEnergy += left * left
            rightEnergy += right * right
            peak = max(peak, max(kotlin.math.abs(left), kotlin.math.abs(right)).toFloat())
            pending += (sum / channels).toFloat()
            if (++merged < merge) continue
            history[SIZE - HOP + filled] = pending / merge
            pending = 0f
            merged = 0
            if (++filled < HOP) continue
            filled = 0
            // 时间取分析窗中点，声音和画面对得更准。
            analyze()
            publish(timeUs + ((frame + 1) / (rate * merge) * 1_000_000f).toLong() - (SIZE / 2 / rate * 1_000_000f).toLong(), values)
            history.copyInto(history, 0, HOP, SIZE)
        }
    }

    private fun analyze() {
        var energy = 0f
        for (index in 0 until SIZE) {
            energy += history[index] * history[index]
            real[index] = history[index] * window[index]
            imaginary[index] = 0f
        }
        fft(real, imaginary)
        for (index in magnitude.indices)
            magnitude[index] = sqrt(real[index] * real[index] + imaginary[index] * imaginary[index]) / (SIZE / 4)
        val level = sqrt(energy / SIZE)
        val quiet = level < .0006f
        store(AudioLevelIndex.LEVEL, level, .12f, quiet)
        store(AudioLevelIndex.BASS, range(30f, 160f), .06f, quiet)
        store(AudioLevelIndex.MID, range(160f, 2_500f), .03f, quiet)
        store(AudioLevelIndex.TREBLE, range(2_500f, 14_000f), .012f, quiet)
        values[AUDIO_LEFT] = sqrt(leftEnergy / (HOP * merge)).toFloat().coerceIn(0f, 1f)
        values[AUDIO_RIGHT] = sqrt(rightEnergy / (HOP * merge)).toFloat().coerceIn(0f, 1f)
        values[AUDIO_PEAK] = peak.coerceIn(0f, 1f)
        leftEnergy = 0.0
        rightEnergy = 0.0
        peak = 0f
        // 短时低频相对滑动均值的突增，供节拍闪光使用。
        val bass = values[AudioLevelIndex.BASS]
        values[AUDIO_BEAT] = ((bass - bassMean) * 2f).coerceIn(0f, 1f)
        bassMean += (bass - bassMean) * .08f
        for (i in 0 until 64) values[AUDIO_WAVE + i] = history[i * SIZE / 64].coerceIn(-1f, 1f)
        for (band in 0 until AUDIO_LEVEL_BANDS)
            store(AudioLevelIndex.BANDS + band, range(audioBandEdge(band), audioBandEdge(band + 1)), .02f * .9f.pow(band / 2f), quiet)
    }

    /** 以近几秒的峰值为满格，轻声和响亮的歌都有起伏；真正安静时不放大底噪。 */
    private fun store(index: Int, value: Float, floor: Float, quiet: Boolean) {
        peaks[index] = max(value, peaks[index] * PEAK_DECAY)
        values[index] = if (quiet) 0f else (value / max(peaks[index], floor)).coerceIn(0f, 1f).pow(.8f)
    }

    private fun range(from: Float, to: Float): Float {
        val bin = rate / SIZE
        val first = (from / bin).toInt().coerceIn(1, magnitude.size - 2)
        val last = (to / bin).toInt().coerceIn(first, magnitude.size - 2)
        if (last > first) {
            var sum = 0f
            for (index in first..last) sum += magnitude[index] * magnitude[index]
            return sqrt(sum / (last - first + 1))
        }
        // 低频段比一格还窄，取中心频率两侧插值，相邻频段才不会完全一样。
        val center = (from + to) / 2f / bin
        val left = center.toInt().coerceIn(0, magnitude.size - 2)
        return magnitude[left] + (magnitude[left + 1] - magnitude[left]) * (center - left).coerceIn(0f, 1f)
    }

    private companion object {
        const val SIZE = 2048
        const val HOP = 1024
        // 约 23 毫秒一帧，8 秒左右衰减一半。
        const val PEAK_DECAY = .998f
    }
}

/** 频段按对数等分 40 Hz～16 kHz。 */
internal fun audioBandEdge(index: Int): Float = 40f * exp(ln(400f) * index / AUDIO_LEVEL_BANDS)

private fun fft(real: FloatArray, imaginary: FloatArray) {
    val size = real.size
    var swap = 0
    for (index in 1 until size) {
        var bit = size shr 1
        while (swap and bit != 0) { swap = swap xor bit; bit = bit shr 1 }
        swap = swap xor bit
        if (index < swap) {
            real[index] = real[swap].also { real[swap] = real[index] }
            imaginary[index] = imaginary[swap].also { imaginary[swap] = imaginary[index] }
        }
    }
    var length = 2
    while (length <= size) {
        val angle = -2.0 * Math.PI / length
        val stepReal = cos(angle).toFloat()
        val stepImaginary = sin(angle).toFloat()
        for (start in 0 until size step length) {
            var turnReal = 1f
            var turnImaginary = 0f
            for (offset in 0 until length / 2) {
                val low = start + offset
                val high = low + length / 2
                val r = real[high] * turnReal - imaginary[high] * turnImaginary
                val i = real[high] * turnImaginary + imaginary[high] * turnReal
                real[high] = real[low] - r
                imaginary[high] = imaginary[low] - i
                real[low] += r
                imaginary[low] += i
                val next = turnReal * stepReal - turnImaginary * stepImaginary
                turnImaginary = turnReal * stepImaginary + turnImaginary * stepReal
                turnReal = next
            }
        }
        length = length shl 1
    }
}

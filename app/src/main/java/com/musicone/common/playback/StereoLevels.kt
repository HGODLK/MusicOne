package com.musicone

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/** 只有分声道频谱订阅者存在时才分配。生产者不等待分析线程，满时丢弃可视化采样。 */
internal class StereoLevels {
    private class Block {
        val left = DoubleArray(2048)
        val right = DoubleArray(2048)
        var count = 0
        var rate = 0
        var timeUs = 0L
    }
    private val blocks = Array(8) { Block() }
    private val writing = AtomicBoolean()
    @Volatile private var head = 0
    @Volatile private var tail = 0
    private val left = FloatArray(32)
    private val frames = Array(384) { FloatArray(64) }
    private val times = LongArray(frames.size)
    private var next = 0
    private var size = 0
    private var rate = 0
    private var expected = Long.MIN_VALUE
    private val l = AudioLevelsAnalyzer { _, values -> values.copyInto(left, 0, AudioLevelIndex.BANDS, AudioLevelIndex.BANDS + 32) }
    private val r = AudioLevelsAnalyzer { time, values ->
        times[next] = time
        left.copyInto(frames[next])
        values.copyInto(frames[next], 32, AudioLevelIndex.BANDS, AudioLevelIndex.BANDS + 32)
        next = (next + 1) % frames.size
        size = min(size + 1, frames.size)
    }

    fun offer(data: DoubleArray, count: Int, channels: Int, sampleRate: Int, timeUs: Long) {
        if (!writing.compareAndSet(false, true)) return
        try {
            var at = 0
            while (at < count) {
                val after = (head + 1) % blocks.size
                if (after == tail) break
                val block = blocks[head]
                block.count = min(count - at, block.left.size)
                block.rate = sampleRate
                block.timeUs = timeUs + at * 1000000L / sampleRate
                for (i in 0 until block.count) {
                    val input = (at + i) * channels
                    block.left[i] = data[input]
                    block.right[i] = data[input + if (channels > 1) 1 else 0]
                }
                at += block.count
                head = after
            }
        } finally { writing.set(false) }
    }

    /** 分析只由一个后台消费者执行，使用实际扬声器时间选窗。 */
    fun read(positionUs: Long?, out: FloatArray) {
        val stop = head
        while (tail != stop) {
            val block = blocks[tail]
            if (rate != block.rate || expected == Long.MIN_VALUE || kotlin.math.abs(block.timeUs - expected) > 1000000L / block.rate + 1) {
                rate = block.rate
                l.configure(rate)
                r.configure(rate)
                size = 0
            }
            l.accept(block.left, block.count, 1, block.timeUs)
            r.accept(block.right, block.count, 1, block.timeUs)
            expected = block.timeUs + block.count * 1000000L / rate
            tail = (tail + 1) % blocks.size
        }
        if (positionUs != null) for (i in 1..size) {
            val index = (next - i + frames.size) % frames.size
            if (positionUs - times[index] in 0L..400000L) {
                frames[index].copyInto(out)
                return
            }
        }
        out.fill(0f)
    }
}

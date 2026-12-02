package com.musicone

import androidx.media3.common.C
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/**
 * 音效层的 PCM 读写：按原声道数交错读成双精度，处理后按原编码写回，格式一个字段都不改。
 * 写回整数时：16 位加 TPDF 抖动；32 位容器里的 24 位有效数据量化到 24 位（低 8 位为零），下游 USB 去低 8 位时不再截断。
 */
internal class AudioEffectPcmCodec {
    private var seed = 0x2545F491

    /** 从 buffer 当前位置读 samples 个样本到 out，不移动 buffer 位置；buffer 须为小端（安卓原生序）。 */
    fun read(buffer: ByteBuffer, encoding: Int, samples: Int, out: DoubleArray) {
        var p = buffer.position()
        when (encoding) {
            C.ENCODING_PCM_16BIT -> for (i in 0 until samples) { out[i] = buffer.getShort(p) / 32768.0; p += 2 }
            C.ENCODING_PCM_24BIT -> for (i in 0 until samples) {
                val x = (buffer.get(p).toInt() and 0xff) or ((buffer.get(p + 1).toInt() and 0xff) shl 8) or (buffer.get(p + 2).toInt() shl 16)
                out[i] = x / 8388608.0
                p += 3
            }
            C.ENCODING_PCM_32BIT -> for (i in 0 until samples) { out[i] = buffer.getInt(p) / 2147483648.0; p += 4 }
            else -> for (i in 0 until samples) { out[i] = buffer.getFloat(p).toDouble(); p += 4 }
        }
    }

    /** 把 samples 个样本按 encoding 写入 dst（从 dst 当前位置起）。effectiveBits 只对 32 位整数容器生效。 */
    fun write(src: DoubleArray, samples: Int, encoding: Int, effectiveBits: Int, dst: ByteBuffer) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> for (i in 0 until samples) {
                val v = src[i] * 32768.0 + tpdf()
                dst.putShort(v.roundToLong().coerceIn(-32768L, 32767L).toInt().toShort())
            }
            C.ENCODING_PCM_24BIT -> for (i in 0 until samples) {
                val x = (src[i] * 8388608.0).roundToLong().coerceIn(-8388608L, 8388607L).toInt()
                dst.put(x.toByte()); dst.put((x shr 8).toByte()); dst.put((x shr 16).toByte())
            }
            C.ENCODING_PCM_32BIT -> if (effectiveBits in 1..24) {
                for (i in 0 until samples) {
                    val x = (src[i] * 8388608.0).roundToLong().coerceIn(-8388608L, 8388607L)
                    dst.putInt((x shl 8).toInt())
                }
            } else {
                for (i in 0 until samples) {
                    dst.putInt((src[i] * 2147483648.0).roundToLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
                }
            }
            // 浮点不在这里限幅：系统混音路径由混音器处理，USB 独占的浮点转整数也会再夹住
            else -> for (i in 0 until samples) dst.putFloat(src[i].toFloat())
        }
    }

    /** 三角分布抖动，幅度 ±1 LSB。 */
    private fun tpdf(): Double = (nextUnit() - nextUnit())

    private fun nextUnit(): Double {
        // xorshift32，播放线程独占，不分配对象
        var x = seed
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        seed = x
        return (x ushr 8) / 16777216.0
    }
}

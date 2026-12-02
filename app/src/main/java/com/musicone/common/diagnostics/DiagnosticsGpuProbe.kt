package com.musicone

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import java.io.File
import java.util.Locale

/**
 * 每秒读一次 GPU 当前频率、大核当前频率与系统发热状态，写进每秒帧汇总，用来区分“系统降频”和“画得多”。
 * 频率文件因机型与权限不同可能读不到，读不到时只记一次事件，之后不再尝试。
 */
internal object DiagnosticsGpuProbe {
    private const val TICK_MS = 1_000L

    private val thread by lazy { HandlerThread("MusicOneDiagGpu").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var gpuFile: File? = null
    private var gpuMaxKhz = 0L
    private var cpuFile: File? = null
    private var power: PowerManager? = null
    @Volatile private var latest = ""

    private val tick = object : Runnable {
        override fun run() {
            runCatching { sample() }
            handler.postDelayed(this, TICK_MS)
        }
    }

    fun start(app: Context) = handler.post {
        power = app.getSystemService(PowerManager::class.java)
        gpuFile = findGpuFile()
        cpuFile = findBigCoreFile()
        MusicOneDiagnostics.event("帧", "GPU 频率：${gpuFile?.path ?: "不可读（已尝试 devfreq／kgsl／mali 常见路径）"}；" +
            "大核频率：${cpuFile?.path ?: "不可读"}")
        handler.post(tick)
    }

    /** 每秒帧汇总里追加的一段，例如 “GPU 450/850MHz 大核 2.1GHz 发热 0 余量 0.42”。 */
    fun latestLine(): String = latest

    private fun sample() {
        if (!MusicOneDiagnostics.recording) return
        val sb = StringBuilder(64)
        gpuFile?.let { f ->
            val khz = readLong(f)?.let(::toKhz)
            if (khz == null) { gpuFile = null; MusicOneDiagnostics.event("帧", "GPU 频率文件读取失败，停止采样：${f.path}") }
            else sb.append("GPU ").append(khz / 1000).append(if (gpuMaxKhz > 0) "/${gpuMaxKhz / 1000}" else "").append("MHz")
        }
        cpuFile?.let { f ->
            val khz = readLong(f)
            if (khz == null) cpuFile = null
            else sb.append(if (sb.isEmpty()) "" else " ").append("大核 ").append(String.format(Locale.US, "%.2f", khz / 1_000_000.0)).append("GHz")
        }
        val pm = power
        if (pm != null && Build.VERSION.SDK_INT >= 29) {
            sb.append(if (sb.isEmpty()) "" else " ").append("发热 ").append(pm.currentThermalStatus)
            if (Build.VERSION.SDK_INT >= 30) {
                val headroom = pm.getThermalHeadroom(10)
                if (!headroom.isNaN()) sb.append(" 余量 ").append(String.format(Locale.US, "%.2f", headroom))
            }
        }
        latest = sb.toString()
    }

    private fun findGpuFile(): File? {
        val candidates = ArrayList<Pair<File, File?>>()
        File("/sys/class/devfreq").listFiles()?.forEach { dir ->
            val name = dir.name.lowercase(Locale.US)
            if (listOf("gpu", "mali", "kgsl", "g3d").any { it in name }) {
                candidates += File(dir, "cur_freq") to File(dir, "max_freq")
            }
        }
        candidates += File("/sys/class/kgsl/kgsl-3d0/gpuclk") to File("/sys/class/kgsl/kgsl-3d0/max_gpuclk")
        candidates += File("/sys/kernel/gpu/gpu_clock") to File("/sys/kernel/gpu/gpu_max_clock")
        candidates += File("/sys/class/misc/mali0/device/clock") to null
        for ((cur, max) in candidates) {
            if (readLong(cur) != null) {
                gpuMaxKhz = max?.let(::readLong)?.let(::toKhz) ?: 0L
                return cur
            }
        }
        return null
    }

    /** 最高频率最高的那一档核心的当前频率文件。 */
    private fun findBigCoreFile(): File? {
        val policies = File("/sys/devices/system/cpu/cpufreq").listFiles { f -> f.name.startsWith("policy") } ?: return null
        return policies.mapNotNull { dir ->
            val max = readLong(File(dir, "cpuinfo_max_freq")) ?: return@mapNotNull null
            val cur = File(dir, "scaling_cur_freq")
            if (readLong(cur) == null) null else max to cur
        }.maxByOrNull { it.first }?.second
    }

    private fun readLong(file: File): Long? = runCatching { file.readText().trim().split(' ').first().toLong() }.getOrNull()

    /** devfreq 以 Hz 计，kgsl／自定义节点多为 Hz 或 kHz，统一换算成 kHz。 */
    private fun toKhz(value: Long): Long = when {
        value > 10_000_000L -> value / 1000L
        value in 1..9_999 -> value * 1000L     // 以 MHz 计的节点
        else -> value
    }
}

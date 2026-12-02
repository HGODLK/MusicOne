package com.musicone

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import androidx.activity.ComponentActivity
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicLong

/**
 * 内测诊断总入口：只在 `-PmusiconeDiagnostics=true` 构建里启用，公开发版是编译期常量 false，调用处整体剔除。
 * 后台记录帧耗时、内存、歌词与自然过渡事件，通过 `dumpsys activity service <包名>/com.musicone.MusicPlaybackService`
 * 读取，同时落盘到 Download/MusicOne/诊断/。所有入口都必须廉价、不阻塞、不分配大对象。
 */
internal object MusicOneDiagnostics {
    const val enabled: Boolean = BuildConfig.MUSICONE_DIAGNOSTICS

    /** 运行时暂停记录（dumpsys 参数 on/off），默认开启。 */
    @Volatile var recording = true
    @Volatile var appContext: Context? = null
        private set
    /** 诊断会话起点（uptime），所有输出的相对时间以它为零点，和帧回报的 vsync 时间同一时钟。 */
    val startedAtUptime: Long = SystemClock.uptimeMillis()
    val startedAtWall: Long = System.currentTimeMillis()

    private val events = DiagnosticsRing<DiagEvent>(4000)
    private val flags = AtomicIntegerArray(DiagFlag.COUNT)
    private val gauges = CopyOnWriteArrayList<Pair<String, () -> Long>>()
    private val weakGroups = ConcurrentHashMap<String, WeakGroup>()
    private val rasterMisses = DiagnosticsRing<RasterMiss>(1024)

    /** 每秒由帧记录器清零汇总的计数。 */
    val lyricFrameCallbacks = AtomicInteger()
    val lyricRowCompositions = AtomicInteger()
    val rasterMissCount = AtomicInteger()
    val rasterMissNanos = AtomicLong()

    fun init(context: Context) {
        if (!enabled) return
        synchronized(this) {
            if (appContext != null) return
            appContext = context.applicationContext
        }
        val app = context.applicationContext
        DiagnosticsFileSink.start(app)
        DiagnosticsMemorySampler.start()
        DiagnosticsMainThreadSampler.start()
        DiagnosticsGpuProbe.start(app)
        app.registerComponentCallbacks(trimCallbacks)
        gauge("封面内存缓存") { ArtworkRepository.memoryCacheBytes() }
        gauge("歌手头像缓存") { ArtistAvatarCache.memoryCacheBytes() }
        gauge("歌词正文位图") { lyricTextRasterRetainedBytes() }
        gauge("歌词注音位图") { lyricRubyRasterRetainedBytes() }
        val runtime = Runtime.getRuntime()
        event("系统", "诊断开始：${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}），" +
            "${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），" +
            "Java 堆上限 ${mb(runtime.maxMemory())}，CPU ${runtime.availableProcessors()} 核")
    }

    /** 主界面窗口挂上帧记录器；Activity 销毁时自动摘除。 */
    fun attachWindow(activity: ComponentActivity) {
        if (!enabled) return
        init(activity)
        if (Build.VERSION.SDK_INT >= 24) DiagnosticsFrameRecorder.attach(activity)
        else event("系统", "Android 7 以下没有逐帧耗时回报，只记录内存与事件")
    }

    fun event(category: String, message: String) {
        if (!enabled || !recording) return
        val e = DiagEvent(SystemClock.uptimeMillis(), System.currentTimeMillis(), category, message)
        events.add(e)
        DiagnosticsFileSink.write(e.format())
        if (Build.VERSION.SDK_INT >= 24) DiagnosticsFrameWindows.kindOf(category, message)?.let { DiagnosticsFrameWindows.mark(it, e.uptime) }
    }

    /** 文案拼接放在开关之后，关闭时不产生字符串。 */
    inline fun event(category: String, message: () -> String) {
        if (enabled && recording) event(category, message())
    }

    fun flag(id: Int, on: Boolean) { if (enabled) flags.set(id, if (on) 1 else 0) }
    fun enter(id: Int) { if (enabled) flags.incrementAndGet(id) }
    fun exit(id: Int) { if (enabled && flags.decrementAndGet(id) < 0) flags.set(id, 0) }

    /** 在一段工作期间标记状态，帧记录会带上这个标记。 */
    inline fun <T> during(id: Int, block: () -> T): T {
        if (!enabled) return block()
        enter(id)
        try { return block() } finally { exit(id) }
    }

    fun flagMask(): Int {
        var mask = 0
        for (i in 0 until DiagFlag.COUNT) if (flags.get(i) > 0) mask = mask or (1 shl i)
        return mask
    }

    fun gauge(name: String, read: () -> Long) { if (enabled) gauges.add(name to read) }

    /** 弱引用跟踪大对象（例如自然过渡片段），采样时只统计仍可达的对象，避免把已回收的算成泄漏。 */
    fun trackWeak(name: String, obj: Any, sizer: (Any) -> Long) {
        if (!enabled) return
        val group = weakGroups.getOrPut(name) { WeakGroup(sizer) }
        synchronized(group) { group.refs.add(WeakReference(obj)) }
    }

    fun rasterMiss(kind: String, bytes: Long, nanos: Long) {
        if (!enabled || !recording) return
        rasterMissCount.incrementAndGet()
        rasterMissNanos.addAndGet(nanos)
        rasterMisses.add(RasterMiss(SystemClock.uptimeMillis(), kind, bytes, nanos))
    }

    fun gaugeLine(): String = buildString {
        gauges.forEach { (name, read) ->
            val bytes = runCatching(read).getOrDefault(-1L)
            if (isNotEmpty()) append("，")
            append(name).append(' ').append(if (bytes < 0) "?" else mb(bytes))
        }
        weakGroups.forEach { (name, group) ->
            val (count, bytes) = synchronized(group) {
                group.refs.removeAll { it.get() == null }
                group.refs.size to group.refs.sumOf { ref -> ref.get()?.let { runCatching { group.sizer(it) }.getOrDefault(0L) } ?: 0L }
            }
            if (isNotEmpty()) append("，")
            append(name).append(' ').append(mb(bytes)).append("（可达 ").append(count).append(" 个）")
        }
    }

    fun eventsBetween(fromUptime: Long, toUptime: Long): List<DiagEvent> =
        events.snapshot().filter { it.uptime in fromUptime..toUptime }

    fun recentEvents(limit: Int, category: String? = null): List<DiagEvent> =
        events.snapshot().let { all -> if (category == null) all else all.filter { it.category == category } }.takeLast(limit)

    fun rasterMissesBetween(fromUptime: Long, toUptime: Long): List<RasterMiss> =
        rasterMisses.snapshot().filter { it.uptime in fromUptime..toUptime }

    fun clear() {
        events.clear()
        rasterMisses.clear()
        DiagnosticsMemorySampler.clear()
        DiagnosticsMainThreadSampler.clear()
        DiagnosticsLyricMotion.clear()
        if (Build.VERSION.SDK_INT >= 24) { DiagnosticsFrameRecorder.clear(); DiagnosticsFrameWindows.clear() }
    }

    /** 相对诊断起点的秒数，三位小数，与帧记录同一时间轴。 */
    fun rel(uptime: Long): String = "%.3f".format(Locale.US, (uptime - startedAtUptime) / 1000.0)

    fun mb(bytes: Long): String = "%.1fMB".format(Locale.US, bytes / 1048576.0)

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            event("内存", "系统内存回调 onTrimMemory level=$level，${DiagnosticsMemorySampler.quickLine()}")
        }
        override fun onLowMemory() { event("内存", "系统内存回调 onLowMemory，${DiagnosticsMemorySampler.quickLine()}") }
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
    }

    private class WeakGroup(val sizer: (Any) -> Long) { val refs = ArrayList<WeakReference<Any>>() }
}

/** 帧记录携带的状态标记位；新增标记同步 [names]。 */
internal object DiagFlag {
    const val PLAYER_VISIBLE = 0
    const val PLAYER_MOVING = 1
    const val LYRICS_OPEN = 2
    const val LYRICS_MOVING = 3
    const val QUEUE_VISIBLE = 4
    const val LYRIC_STEP = 5
    const val LYRIC_LAYER = 6
    const val PLAYING = 7
    const val AUTOMIX_ANALYSIS = 8
    const val AUTOMIX_DECODE = 9
    const val AUTOMIX_VOX = 10
    const val AUTOMIX_MIX = 11
    const val AUTOMIX_TRANSITION = 12
    const val DIAG_SAMPLING = 13
    const val COUNT = 14

    private val names = arrayOf("播放页", "播放页动", "歌词开", "歌词开合", "队列", "切句", "歌词图层交接", "播放中",
        "过渡分析", "过渡解码", "人声检测", "原生混音", "过渡片段", "诊断采样")

    fun describe(mask: Int): String {
        if (mask == 0) return "-"
        return buildString {
            for (i in 0 until COUNT) if (mask and (1 shl i) != 0) { if (isNotEmpty()) append('|'); append(names[i]) }
        }
    }
}

internal class DiagEvent(val uptime: Long, val wall: Long, val category: String, val message: String) {
    // 记录时格式化一次（落盘本来就要），读取输出时直接复用
    private val line = "${wallFormat(wall)} t=${MusicOneDiagnostics.rel(uptime)} [$category] $message"
    fun format(): String = line
}

internal class RasterMiss(val uptime: Long, val kind: String, val bytes: Long, val nanos: Long)

private val wallFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
}

internal fun wallFormat(wall: Long): String = wallFormatter.get()!!.format(Date(wall))

/** 定长环形缓冲，满了覆盖最旧的。 */
internal class DiagnosticsRing<T>(private val capacity: Int) {
    private val items = arrayOfNulls<Any>(capacity)
    private var next = 0
    private var size = 0

    @Synchronized fun add(item: T) {
        items[next] = item
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    /** 从旧到新。 */
    @Suppress("UNCHECKED_CAST")
    @Synchronized fun snapshot(): List<T> {
        val out = ArrayList<T>(size)
        val start = (next - size + capacity) % capacity
        for (i in 0 until size) out.add(items[(start + i) % capacity] as T)
        return out
    }

    @Synchronized fun clear() { items.fill(null); next = 0; size = 0 }
}

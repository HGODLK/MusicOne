package com.musicone.playerstyle.preview

import android.app.KeyguardManager
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.musicone.ArtworkColorFieldRepository
import com.musicone.ArtworkRepository
import com.musicone.LyricLoadState
import com.musicone.artworkIdentity
import com.musicone.playerstyle.MSCS_LYRICS_STATE
import com.musicone.playerstyle.MscsAssets
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.MscsPageState
import com.musicone.playerstyle.PreparedPreset
import com.musicone.playerstyle.createMscsRuntime
import com.musicone.playerstyle.parseMscsStateDefinitions
import com.musicone.source.sdk.SourceLyricTiming
import com.musicone.sourceintegration.SourcePlayerDataCache
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

/** 此刻不能截图，稍后可以再试；[message] 直接给用户和模型看。 */
internal class SnapshotUnavailable(message: String) : IllegalStateException(message)

internal class PlayerSnapshot(val shot: PlayerShot, val image: ByteArray, val width: Int, val height: Int,
    /** 画面里有一直在动的内容，取到的是其中一刻。 */ val moving: Boolean, val elements: PreviewReport, val previewStats: org.json.JSONObject? = null)

/**
 * 在私有虚拟屏里把播放器画出来并取图。一批图共用一块虚拟屏，取完立即销毁；同一时间只有一批。
 * 熄屏、锁屏时不创建。失败、超时和取消都会走到销毁。
 */
internal class PlayerSnapshotter(context: Context) {
    private val app = context.applicationContext

    /** [onShot] 每取到一张就调用；超时时已经取到的照样有效，返回没来得及截的张数。 */
    suspend fun capture(pack: MscsPackage, shots: List<PlayerShot>, song: PreviewSong, onShot: suspend (PlayerSnapshot) -> Unit): Int {
        var done = 0
        val finished = withTimeoutOrNull(BATCH_TIMEOUT_MS + SHOT_TIMEOUT_MS * shots.size) {
            running.withLock {
                requireScreen()
                val works = prepare(pack, shots, song)
                withContext(Dispatchers.Main) {
                    val stage = SnapshotStage(app, works.maxOf { it.device.widthPx }, works.maxOf { it.device.heightPx })
                    try {
                        // 系统不给窗口时按“现在截不了”处理，布局信息照样能给。
                        try { stage.open() } catch (error: RuntimeException) {
                            throw error as? SnapshotUnavailable ?: SnapshotUnavailable("系统没有给出离屏画面，等回到应用再截") }
                        for (work in works) {
                            requireScreen()
                            val snapshot = stage.shoot(work)
                            withContext(Dispatchers.IO) { onShot(snapshot) }
                            done++
                        }
                    } finally { withContext(NonCancellable) { stage.close() } }
                }
            }
            true
        }
        if (finished == null && done == 0) throw SnapshotUnavailable("这次没能截到画面，等回到应用再截；可以先看布局信息")
        return shots.size - done
    }

    suspend fun record(pack: MscsPackage, shot: PlayerShot, output: java.io.File, plan: PreviewPlan) {
        running.withLock {
            requireScreen()
            val initial = prepare(pack, listOf(shot), sampleSong()).single()
            val control = PreviewRecording()
            val work = PreviewWork(shot,initial.device,initial.preset,initial.song,initial.lyrics,control)
            val w = (work.device.widthPx+1) and -2
            val h = (work.device.heightPx+1) and -2
            val recorder = prepareRecorder(output,w,h,plan.fps)
            try {
                withContext(Dispatchers.Main) {
                    val stage = SnapshotStage(app,w,h)
                    try {
                        stage.open(recorder.surface)
                        recorder.start()
                        stage.replay(work,plan,::requireScreen)
                        withContext(Dispatchers.IO) { recorder.stop() }
                    } finally { withContext(NonCancellable) { stage.close() } }
                }
            } finally { recorder.release() }
        }
    }

    private fun requireScreen() {
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!power.isInteractive || keyguard.isKeyguardLocked) throw SnapshotUnavailable("屏幕已关闭或锁定，等回到应用再截；可以先看布局信息")
    }

    /** 封面、取色、字体和歌词先在后台备好，进入界面时直接可用。 */
    private suspend fun prepare(pack: MscsPackage, shots: List<PlayerShot>, song: PreviewSong): List<PreviewWork> {
        val cover = song.track.artworkUrl?.let { withTimeoutOrNull(COVER_TIMEOUT_MS) { ArtworkRepository.load(it) } }
        return withContext(Dispatchers.Default) {
            ArtworkColorFieldRepository.prepare(song.track.artworkIdentity(), cover)
            val lyrics = SourcePlayerDataCache().lyrics(song.track, song.lyrics.takeIf { it == LyricLoadState.READY } ?: LyricLoadState.UNAVAILABLE) {
                SourceLyricTiming() }
            shots.map { shot ->
                val preset = PreparedPreset(pack) { createMscsRuntime(app, it, PREVIEW_STYLE_KEY, pageState(it, shot)) }
                val duration = song.track.durationMs.coerceAtLeast(0L)
                val simulated = shot.positionMs?.let { PreviewSong(song.track, song.queue, it.coerceAtMost(duration), song.lyrics, song.fromCurrent) }
                shot.seekMs?.let {
                    preset.runtime.seeking = true
                    preset.runtime.simulatedSeek = it.coerceAtMost(duration)
                }
                preset.runtime.simulatedTime = shot.elapsedMs
                preset.runtime.inspect = shot.inspect
                PreviewWork(shot, previewDevice(app, shot.form), preset, simulated ?: song, lyrics)
            }
        }
    }

    /** 页面开关直接处在要求的位置，不读也不写用户保存的状态。 */
    private fun pageState(pack: MscsPackage, shot: PlayerShot) = MscsPageState(parseMscsStateDefinitions(pack.manifest), null, { null }, {}).apply {
        shot.states.forEach { name -> set(name.removePrefix("!"), !name.startsWith("!")) }
    }

    private companion object {
        val running = Mutex()
        const val BATCH_TIMEOUT_MS = 6_000L
        const val SHOT_TIMEOUT_MS = 7_000L
        const val COVER_TIMEOUT_MS = 3_000L
    }
}

/** 一块虚拟屏和里面的界面；除取帧外都在主线程使用。 */
private class SnapshotStage(private val app: Context, private val width: Int, private val height: Int) {
    private val owner = StageOwner()
    private val thread = HandlerThread("player-snapshot")
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var root: ComposeView? = null
    private var work by mutableStateOf<PreviewWork?>(null)
    private val frameLock = Any()
    private var latest: Image? = null
    @Volatile private var lastFrameAt = 0L
    @Volatile private var composedAt = 0L
    private var observedFrames = 0
    private var maxIntervalMs = 0L

    suspend fun replay(next: PreviewWork, plan: PreviewPlan, check: () -> Unit) {
        work = next
        withTimeoutOrNull(5000L) {
            while (composedAt == 0L || next.recording?.actions == null) delay(10)
            true
        } ?: throw SnapshotUnavailable("预览没有就绪")
        plan.perform(requireNotNull(root), requireNotNull(next.recording?.actions), check)
    }

    fun open(output: android.view.Surface? = null) {
        val surface = output ?: run {
        thread.start()
        val frames = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).also { reader = it }
        frames.setOnImageAvailableListener({ source ->
            synchronized(frameLock) {
                val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@synchronized
                latest?.close()
                latest = image
                val now = SystemClock.uptimeMillis()
                if (observedFrames++ > 0) maxIntervalMs = maxOf(maxIntervalMs, now - lastFrameAt)
                lastFrameAt = now
            }
        }, Handler(thread.looper))
        frames.surface
        }
        val manager = app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val screen = manager.createVirtualDisplay("player-snapshot", width, height, DENSITY_DPI, surface, 0)
            ?: throw SnapshotUnavailable("系统没有给出离屏画面，等回到应用再截")
        display = screen
        val window = Presentation(app, screen.display).also { presentation = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.window?.setType(WindowManager.LayoutParams.TYPE_PRIVATE_PRESENTATION)
        owner.start()
        val view = ComposeView(window.context).also { root = it }
        view.setContent {
            CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides owner) {
                work?.let { current -> key(current) { PreviewPage(current) { if (composedAt == 0L) composedAt = SystemClock.uptimeMillis() } } }
            }
        }
        window.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        window.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(owner)
            decor.setViewTreeSavedStateRegistryOwner(owner)
        }
        window.show()
    }

    suspend fun shoot(next: PreviewWork): PlayerSnapshot {
        composedAt = 0L
        synchronized(frameLock) { observedFrames = 0; maxIntervalMs = 0L }
        work = next
        val moving = !awaitStill(next.preset.runtime.assets, previewSettleMs(next))
        val report = readPreview((root?.getChildAt(0) as? RootForTest)?.semanticsOwner, next)
        val device = next.device
        return withContext(Dispatchers.Default) {
            val bitmap = synchronized(frameLock) { latest?.let { copyFrame(it, device.widthPx, device.heightPx) } }
                ?: throw SnapshotUnavailable("没有取到画面，等回到应用再截；可以先看布局信息")
            val checked = report.withContrast(bitmap)
            val stats = if (!next.shot.inspect) null else synchronized(frameLock) {
                org.json.JSONObject().put("frames", observedFrames).put("maxIntervalMs", maxIntervalMs)
                    .put("previewMs", SystemClock.uptimeMillis() - composedAt)
            }
            val rendered = if (next.shot.outline) checked.outline(bitmap) else bitmap
            val scale = (LONG_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
            val small = if (scale == 1f) rendered else Bitmap.createScaledBitmap(rendered, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
            val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            PlayerSnapshot(next.shot, bytes, small.width, small.height, moving, checked, stats)
        }
    }

    /** 画面出来以后连续一小段时间没有新帧，就是入场、过渡和图片都到位了；一直在动的画面等到有限的动画走完为止。 */
    private suspend fun awaitStill(assets: MscsAssets, settleMs: Long): Boolean {
        while (true) {
            delay(POLL_MS)
            val start = composedAt
            if (start == 0L || lastFrameAt < start || assets.isDecoding) continue
            val now = SystemClock.uptimeMillis()
            if (now - maxOf(lastFrameAt, start) >= QUIET_MS) return true
            if (now - start >= settleMs) return false
        }
    }

    private fun copyFrame(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val stride = plane.rowStride / plane.pixelStride
        val whole = Bitmap.createBitmap(stride, image.height, Bitmap.Config.ARGB_8888)
        whole.copyPixelsFromBuffer(plane.buffer.apply { rewind() })
        return Bitmap.createBitmap(whole, 0, 0, width.coerceAtMost(whole.width), height.coerceAtMost(whole.height))
    }

    fun close() {
        runCatching { work = null }
        runCatching { root?.disposeComposition() }
        runCatching { presentation?.dismiss() }
        owner.stop()
        runCatching { display?.release() }
        synchronized(frameLock) { latest?.close(); latest = null }
        runCatching { reader?.setOnImageAvailableListener(null, null); reader?.close() }
        if (thread.isAlive) thread.quitSafely()
    }

    private companion object {
        const val DENSITY_DPI = 320
        const val LONG_SIDE = 1280
        const val POLL_MS = 40L
        const val QUIET_MS = 300L
    }
}

/** 布局里写明的最长一段有限动画，加上宿主自带的过渡；超过它还在动的就是循环动画。 */
internal fun previewSettleMs(work: PreviewWork): Long {
    var longest = 0.0
    fun visit(value: Any?) {
        when (value) {
            is org.json.JSONObject -> {
                val loop = value.opt("loop")
                if (loop != true) longest = maxOf(longest, value.optDouble("duration", 0.0) * ((loop as? Number)?.toInt() ?: 1).coerceAtLeast(1) +
                    value.optDouble("delay", 0.0))
                value.keys().forEach { visit(value.opt(it)) }
            }
            is JSONArray -> for (index in 0 until value.length()) visit(value.opt(index))
        }
    }
    visit(work.preset.layout(work.device.form))
    return longest.toLong().coerceAtMost(3_500L) + 1_500L
}

/** 虚拟屏里的界面用自己的生命周期和返回键，不与应用页面相连。 */
private class StageOwner : SavedStateRegistryOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = saved.savedStateRegistry
    override val onBackPressedDispatcher = OnBackPressedDispatcher {}

    fun start() { saved.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun stop() { if (registry.currentState != Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.DESTROYED }
}

/** 校验截图要求的状态名；只有草稿自己声明的开关、歌词和收藏能直接设定。 */
internal fun requirePreviewStates(pack: MscsPackage, states: Set<String>) {
    val known = parseMscsStateDefinitions(pack.manifest).map { it.key } + MSCS_LYRICS_STATE + "favorite"
    states.firstOrNull { it.removePrefix("!") !in known }?.let {
        throw IllegalArgumentException("草稿没有状态 $it，可用：${known.distinct().joinToString("、")}；前面加 ! 表示关上") }
}

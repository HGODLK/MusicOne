package com.musicone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Android 媒体音量后端：默认操作 STREAM_MUSIC，静默写入不弹系统浮窗；
 * USB 独占输出工作时改走其实际生效的本地档位；设备切换、静音与固定音量设备都按真实可调范围处理。
 */
internal class AndroidMediaVolumePlatform(context: Context) : MediaVolumePlatform {
    private val app = context.applicationContext
    private val audio = runCatching {
        app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()
    private var receiver: BroadcastReceiver? = null
    private var callback: (() -> Unit)? = null
    private var deviceScope: CoroutineScope? = null
    private var attachedGain: SystemMediaVolumeGain? = null
    private val gainListener: () -> Unit = { notifyChange() }

    private fun streamMax(manager: AudioManager): Int =
        runCatching { manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1).coerceAtLeast(1)

    private fun streamMin(manager: AudioManager, max: Int): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { manager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0).coerceIn(0, max)
        } else 0

    private fun isMuted(manager: AudioManager): Boolean =
        runCatching { manager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)

    private fun systemLevel(manager: AudioManager): MediaVolumeLevel {
        val max = streamMax(manager)
        val value = runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0).coerceIn(0, max)
        return MediaVolumeLevel(value, streamMin(manager, max), max, isMuted(manager), local = false)
    }

    override fun read(): MediaVolumeLevel {
        val manager = audio ?: return MediaVolumeLevel(0, 0, 1, muted = true, local = false)
        UsbExclusiveVolumeKeys.activeGain?.let { return it.volumeLevel() }
        return systemLevel(manager)
    }

    override fun writeStep(step: Int): Boolean {
        val manager = audio ?: return false
        UsbExclusiveVolumeKeys.activeGain?.let { gain ->
            attachGain()
            return gain.setStepSilently(step)
        }
        val fixed = runCatching { manager.isVolumeFixed }.getOrDefault(false)
        if (fixed) return false
        val max = streamMax(manager)
        val min = streamMin(manager, max)
        val target = step.coerceIn(min, max)
        val before = runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(target)
        val muted = isMuted(manager)
        if (target == before && !muted) return false
        val wrote = runCatching {
            if (muted && target > 0) {
                runCatching { manager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
            }
            // flags 传 0：静默写入，不弹系统音量面板。
            manager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            val after = runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(before)
            after == target || !muted && target == before
        }.getOrElse { false }
        return wrote
    }

    override fun startObserving(onChange: () -> Unit) {
        callback = onChange
        attachGain()
        if (receiver == null) {
            val registered = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action != ACTION_VOLUME_CHANGED) return
                    val stream = runCatching {
                        intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                    }.getOrDefault(-1)
                    if (stream == -1 || stream == AudioManager.STREAM_MUSIC) notifyChange()
                }
            }
            val filter = IntentFilter(ACTION_VOLUME_CHANGED)
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(registered, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    app.registerReceiver(registered, filter)
                }
                true
            }.getOrDefault(false)
            if (ok) receiver = registered
        }
        if (deviceScope == null) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            deviceScope = scope
            scope.launch {
                combine(
                    AudioOutputDeviceMonitor.current,
                    UsbAudioOutputStatus.current,
                    BluetoothAudioRoute.deviceName,
                ) { _, _, _ -> }.collect { notifyChange() }
            }
        }
    }

    override fun stopObserving() {
        callback = null
        receiver?.let { registered -> runCatching { app.unregisterReceiver(registered) } }
        receiver = null
        deviceScope?.cancel()
        deviceScope = null
        attachedGain?.removeVolumeListener(gainListener)
        attachedGain = null
    }

    private fun attachGain() {
        val gain = UsbExclusiveVolumeKeys.activeGain
        if (gain === attachedGain) return
        attachedGain?.removeVolumeListener(gainListener)
        attachedGain = gain
        gain?.addVolumeListener(gainListener)
    }

    private fun notifyChange() {
        attachGain()
        callback?.invoke()
    }

    private companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    }
}

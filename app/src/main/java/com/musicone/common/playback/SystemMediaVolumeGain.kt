package com.musicone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.pow

/** 把系统媒体音量曲线换算为 USB 独占输出使用的软件增益，并监听系统媒体音量变化广播即时刷新。 */
internal class SystemMediaVolumeGain(context: Context) {
    private val applicationContext = context.applicationContext
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var cachedGain = 1f
    @Volatile private var refreshAfterMs = 0L
    private var localVolume: Int? = null
    private var overriddenSystemVolume = -1
    private var volumeToast: android.widget.Toast? = null
    private var volumeReceiver: BroadcastReceiver? = null
    private var systemListener: (() -> Unit)? = null
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /** 注册系统媒体音量变化广播，拉动音量条或后台按键时立即失效缓存并回调。 */
    @Synchronized fun startObserving(onChanged: () -> Unit) {
        systemListener = onChanged
        if (volumeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != ACTION_VOLUME_CHANGED) return
                val streamType = runCatching {
                    intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                }.getOrDefault(-1)
                if (streamType == AudioManager.STREAM_MUSIC) {
                    refreshAfterMs = 0L
                    onChanged()
                }
            }
        }
        val filter = IntentFilter(ACTION_VOLUME_CHANGED)
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                applicationContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                applicationContext.registerReceiver(receiver, filter)
            }
            true
        }.getOrDefault(false)
        if (registered) volumeReceiver = receiver
    }

    @Synchronized fun stopObserving() {
        systemListener = null
        val receiver = volumeReceiver ?: return
        volumeReceiver = null
        runCatching { applicationContext.unregisterReceiver(receiver) }
    }

    /** 音量条与 @volume 信号订阅 USB 独占本地档位的变化。 */
    @Synchronized fun addVolumeListener(listener: () -> Unit) { listeners.add(listener) }

    @Synchronized fun removeVolumeListener(listener: () -> Unit) { listeners.remove(listener) }

    private fun notifyVolumeChanged() {
        systemListener?.let { runCatching { it() } }
        listeners.toList().forEach { runCatching { it() } }
    }

    private fun streamMin(maximum: Int): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }
                .getOrDefault(0).coerceIn(0, maximum)
        } else 0

    /** 当前真正生效的档位：USB 独占使用本地档位时给出本地范围，否则给出系统媒体音量范围。 */
    @Synchronized fun volumeLevel(): MediaVolumeLevel {
        val maximum = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(1).coerceAtLeast(1)
        val systemVolume = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        if (localVolume != null && systemVolume != overriddenSystemVolume) localVolume = null
        localVolume?.let { local ->
            return MediaVolumeLevel(local, 0, maximum, local <= 0, local = true)
        }
        val muted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        return MediaVolumeLevel(systemVolume, streamMin(maximum), maximum, muted, local = false)
    }

    /**
     * 音量条使用的静默写入：不改系统浮窗、不弹 Toast；固定音量设备或系统写入被拒时退回本地档位，
     * 让 USB 独占输出实际生效的音量仍然可调。
     */
    @Synchronized fun setStepSilently(step: Int): Boolean {
        val maximum = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(1).coerceAtLeast(1)
        val minimum = streamMin(maximum)
        val systemBefore = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        if (localVolume != null && systemBefore != overriddenSystemVolume) localVolume = null
        val fixed = runCatching { audioManager.isVolumeFixed }.getOrDefault(false)
        if (localVolume != null || fixed) {
            val target = step.coerceIn(0, maximum)
            if (localVolume == target && overriddenSystemVolume == systemBefore) {
                refreshAfterMs = 0L
                return false
            }
            localVolume = target
            overriddenSystemVolume = systemBefore
            // 音量条静默写入时不留下音量键触发的宿主提示。
            volumeToast?.cancel()
            volumeToast = null
            refreshAfterMs = 0L
            notifyVolumeChanged()
            return true
        }
        val target = step.coerceIn(minimum, maximum)
        val muted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        if (target == systemBefore && !muted) {
            refreshAfterMs = 0L
            return false
        }
        val wrote = runCatching {
            if (muted && target > 0) {
                runCatching { audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) }
            }
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            true
        }.getOrElse { false }
        val after = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(systemBefore)
        if (!wrote || (after == systemBefore && target != systemBefore)) {
            // 勿扰模式等拒绝写入时退回本地档位，避免音量条看似可调但实际无声变化。
            localVolume = step.coerceIn(0, maximum)
            overriddenSystemVolume = after
            volumeToast?.cancel()
            volumeToast = null
            refreshAfterMs = 0L
            notifyVolumeChanged()
            return true
        }
        refreshAfterMs = 0L
        notifyVolumeChanged()
        return true
    }

    @Synchronized fun adjust(direction: Int) {
        val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val before = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (localVolume != null && before != overriddenSystemVolume) localVolume = null
        val current = localVolume ?: before
        val requested = (current + direction).coerceIn(0, maximum)
        if (localVolume == null && !audioManager.isVolumeFixed) {
            runCatching {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            }
        }
        val after = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (localVolume != null || (after == before && requested != before)) {
            // 厂商固定音量或未改变媒体档位时，直接调整独占 PCM 的软件增益。
            localVolume = requested
            overriddenSystemVolume = after
            volumeToast?.cancel()
            volumeToast = android.widget.Toast.makeText(applicationContext,
                "USB 音量 ${requested * 100 / maximum}%", android.widget.Toast.LENGTH_SHORT).also { it.show() }
        }
        refreshAfterMs = 0L
        notifyVolumeChanged()
    }

    @Synchronized fun current(): Float {
        val now = SystemClock.elapsedRealtime()
        if (now < refreshAfterMs) return cachedGain
        cachedGain = readGain()
        refreshAfterMs = now + REFRESH_INTERVAL_MS
        return cachedGain
    }

    private fun readGain(): Float {
        val systemVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (localVolume != null && systemVolume != overriddenSystemVolume) localVolume = null
        if (localVolume == null && audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) return 0f
        val volume = localVolume ?: systemVolume
        if (volume <= 0) return 0f
        val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (localVolume != null) return usbFallbackVolumeGain(volume, maximum)
        if (volume >= maximum) return 1f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decibels = runCatching {
                // 独占时保留的静音 AudioTrack 指向内置扬声器，音量键也沿用这条媒体音量曲线。
                audioManager.getStreamVolumeDb(
                    AudioManager.STREAM_MUSIC,
                    volume,
                    android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                )
            }.getOrNull()
            val maxDecibels = runCatching {
                audioManager.getStreamVolumeDb(
                    AudioManager.STREAM_MUSIC,
                    maximum,
                    android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                )
            }.getOrNull()
            return usbSystemVolumeGain(volume, maximum, decibels, maxDecibels)
        }
        return usbFallbackVolumeGain(volume, maximum)
    }

    private companion object {
        const val REFRESH_INTERVAL_MS = 100L
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    }
}

/**
 * 把系统媒体音量档位与分贝表换算为相对满档的线性增益。
 * 荣耀／华为等机型内置扬声器满档可能带负分贝保护余量，需相对满档分贝归一化，
 * 避免满格系统音量在 USB 独占下仍被大幅衰减。
 */
internal fun usbSystemVolumeGain(
    volume: Int,
    maximum: Int,
    decibels: Float?,
    maxDecibels: Float?,
): Float {
    val ceiling = maximum.coerceAtLeast(1)
    if (volume <= 0) return 0f
    if (volume >= ceiling) return 1f
    if (decibels == Float.NEGATIVE_INFINITY) return 0f
    val reference = maxDecibels?.takeIf { it.isFinite() } ?: 0f
    if (decibels != null && decibels.isFinite() && decibels < reference) {
        return 10.0.pow((decibels - reference) / 20.0).toFloat().coerceIn(0f, 1f)
    }
    return usbFallbackVolumeGain(volume, ceiling)
}

internal fun usbFallbackVolumeGain(volume: Int, maximum: Int): Float {
    val fraction = (volume.toFloat() / maximum.coerceAtLeast(1)).coerceIn(0f, 1f)
    return fraction * fraction
}

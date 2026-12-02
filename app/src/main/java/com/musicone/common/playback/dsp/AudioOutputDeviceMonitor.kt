package com.musicone

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 音效按设备记忆用的输出设备身份；key 稳定存盘，label 给人看。 */
internal data class AudioOutputDevice(val key: String, val label: String) {
    companion object {
        val SPEAKER = AudioOutputDevice("speaker", "本机外放")
        val WIRED = AudioOutputDevice("wired", "有线耳机")
    }
}

/** 系统报告的一个输出设备（类型 + 名称），便于脱离安卓对象单测。 */
internal data class AudioOutputCandidate(val type: Int, val name: String?)

/**
 * 判定当前实际输出设备。USB 独占／系统 Bit-Perfect 时以 USB 状态为准（独占期间系统路由在外放上放静音占位轨，不能看系统路由）；
 * LG 原生只走 3.5mm；其余看系统给媒体流的路由（安卓 13 起直接查询，旧版本按蓝牙 > USB > 有线 > 外放推断）。
 * 有线耳机无法区分具体型号，共用一份；蓝牙、USB 按设备名区分，同名设备共用。
 */
internal fun resolveAudioOutputDevice(
    usb: UsbAudioOutputSnapshot,
    lgActive: Boolean,
    routedBluetooth: String?,
    mediaRoute: AudioOutputCandidate?,
    outputs: List<AudioOutputCandidate>,
): AudioOutputDevice {
    if (usb.route == UsbAudioOutputRoute.DIRECT_UAC2 || usb.route == UsbAudioOutputRoute.SYSTEM_BIT_PERFECT) {
        return namedDevice("usb", usb.deviceName, "USB 音频设备")
    }
    if (lgActive) return AudioOutputDevice.WIRED
    mediaRoute?.let { return candidateDevice(it) }
    if (!routedBluetooth.isNullOrBlank()) return namedDevice("bt", routedBluetooth, "蓝牙音频设备")
    val ordered = outputs.sortedBy { candidate ->
        when {
            isBluetoothAudioDevice(candidate.type) -> 0
            candidate.type in USB_TYPES -> 1
            candidate.type in WIRED_TYPES -> 2
            else -> 3
        }
    }
    return ordered.firstOrNull { it.type in USB_TYPES || it.type in WIRED_TYPES || isBluetoothAudioDevice(it.type) }
        ?.let(::candidateDevice) ?: AudioOutputDevice.SPEAKER
}

private fun candidateDevice(candidate: AudioOutputCandidate): AudioOutputDevice = when {
    isBluetoothAudioDevice(candidate.type) -> namedDevice("bt", candidate.name, "蓝牙音频设备")
    candidate.type in USB_TYPES -> namedDevice("usb", candidate.name, "USB 音频设备")
    candidate.type in WIRED_TYPES -> AudioOutputDevice.WIRED
    else -> AudioOutputDevice.SPEAKER
}

private fun namedDevice(kind: String, name: String?, fallback: String): AudioOutputDevice {
    val label = name?.trim()?.takeIf(String::isNotEmpty) ?: fallback
    return AudioOutputDevice("$kind:${label.lowercase()}", label)
}

private val USB_TYPES = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY)
private val WIRED_TYPES = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_LINE_ANALOG)

/** 监听插拔、蓝牙连接与 USB／LG 输出状态，随时给出当前设备。 */
internal object AudioOutputDeviceMonitor {
    private val mutable = MutableStateFlow(AudioOutputDevice.SPEAKER)
    val current = mutable.asStateFlow()
    private var audio: AudioManager? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun initialize(context: Context) {
        if (audio != null) return
        val manager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audio = manager
        val handler = Handler(Looper.getMainLooper())
        manager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refresh()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refresh()
        }, handler)
        scope.launch {
            combine(UsbAudioOutputStatus.current, PlaybackOutputStatus.lg, BluetoothAudioRoute.deviceName) { _, _, _ -> }
                .collect { refresh() }
        }
    }

    fun refresh() {
        val manager = audio ?: return
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        // 安卓 13 起可直接查媒体流路由；它只给类型和地址，名称从输出设备列表里按地址找
        val media = if (Build.VERSION.SDK_INT >= 33) runCatching {
            manager.getAudioDevicesForAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .firstOrNull()?.let { route ->
                    val match = outputs.firstOrNull { it.type == route.type && it.address == route.address }
                        ?: outputs.firstOrNull { it.type == route.type }
                    AudioOutputCandidate(route.type, match?.productName?.toString())
                }
        }.getOrNull() else null
        mutable.value = resolveAudioOutputDevice(
            usb = UsbAudioOutputStatus.current.value,
            lgActive = PlaybackOutputStatus.lg.value != null,
            routedBluetooth = BluetoothAudioRoute.deviceName.value,
            mediaRoute = media,
            outputs = outputs.map { AudioOutputCandidate(it.type, it.productName?.toString()) },
        )
    }
}

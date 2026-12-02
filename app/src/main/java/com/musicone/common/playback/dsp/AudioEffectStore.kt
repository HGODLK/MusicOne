package com.musicone

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** 已保存配置的设备。 */
internal data class AudioEffectDeviceRecord(val key: String, val label: String, val config: AudioEffectConfig)

/**
 * 音效配置的唯一持有者（主线程读写）：按设备记忆、全局配置、用户预设。
 * 当前生效的配置每次变化都发布给 [AudioEffectRuntime]；整份状态作为一个 JSON 字符串在后台线程落盘（拖动滑块时只写最新一份）。
 */
internal object AudioEffectStore {
    /** 按设备独立记忆；关掉后所有设备共用一份全局配置。 */
    var perDevice by mutableStateOf(true)
        private set
    var device by mutableStateOf(AudioOutputDevice.SPEAKER)
        private set
    /** 当前设备（或全局）正在生效的配置。 */
    var config by mutableStateOf(AudioEffectConfig.DEFAULT)
        private set
    var devices by mutableStateOf<Map<String, AudioEffectDeviceRecord>>(emptyMap())
        private set
    var globalConfig by mutableStateOf(AudioEffectConfig.DEFAULT)
        private set
    var userPresets by mutableStateOf<List<AudioEffectPreset>>(emptyList())
        private set

    private var writer: LatestPreferenceStringWriter? = null
    private var persistPending = false

    /** 拖动滑块期间只更新内存配置并发布给音频，松手（置回 false）后再统一落盘一次。 */
    var deferPersist = false
        set(value) {
            field = value
            if (!value && persistPending) persist()
        }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun initialize(context: Context) {
        if (writer != null) return
        val preferences = context.applicationContext.getSharedPreferences("audio_effects", Context.MODE_PRIVATE)
        writer = LatestPreferenceStringWriter(preferences, KEY_STATE)
        runCatching { JSONObject(preferences.getString(KEY_STATE, null) ?: "{}") }.getOrNull()?.let(::load)
        AudioOutputDeviceMonitor.initialize(context)
        AudioOutputDeviceMonitor.refresh()
        device = AudioOutputDeviceMonitor.current.value
        resolveActive()
        // 插拔耳机、连接蓝牙或 USB 时自动换到该设备上次的配置
        scope.launch {
            AudioOutputDeviceMonitor.current.collect { next ->
                if (next != device) {
                    device = next
                    resolveActive()
                }
            }
        }
    }

    /** 修改当前生效的配置（按设备记忆时存到当前设备名下）。 */
    fun update(transform: (AudioEffectConfig) -> AudioEffectConfig) {
        val next = transform(config)
        if (next == config) return
        config = next
        if (perDevice) {
            devices = devices + (device.key to AudioEffectDeviceRecord(device.key, device.label, next))
        } else {
            globalConfig = next
        }
        AudioEffectRuntime.publish(next)
        persist()
    }

    fun changePerDevice(enabled: Boolean) {
        if (perDevice == enabled) return
        perDevice = enabled
        resolveActive()
        persist()
    }

    /** 清除某设备的记忆；当前设备被清除时回到平直／关闭。 */
    fun clearDevice(key: String) {
        if (key !in devices) return
        devices = devices - key
        if (perDevice && key == device.key) resolveActive()
        persist()
    }

    fun applyPreset(preset: AudioEffectPreset) = update { preset.applyTo(it) }

    /** 保存或覆盖同名用户预设；返回 false 表示与内置预设重名。 */
    fun savePreset(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || AudioEffectPresets.isBuiltInName(trimmed)) return false
        val preset = AudioEffectPreset.capture(trimmed, config)
        userPresets = userPresets.filterNot { it.name == trimmed } + preset
        update { it.copy(presetName = trimmed) }
        persist()
        return true
    }

    fun renamePreset(from: String, to: String): Boolean {
        val target = to.trim()
        if (target.isEmpty() || AudioEffectPresets.isBuiltInName(target)) return false
        if (target != from && userPresets.any { it.name == target }) return false
        userPresets = userPresets.map { if (it.name == from) it.copy(name = target) else it }
        renameReferences(from, target)
        persist()
        return true
    }

    fun deletePreset(name: String) {
        userPresets = userPresets.filterNot { it.name == name }
        renameReferences(name, null)
        persist()
    }

    /** 预设改名或删除后，所有设备配置里引用旧名字的同步改掉（删除则显示为自定义，参数不变）。 */
    private fun renameReferences(from: String, to: String?) {
        devices = devices.mapValues { (_, record) ->
            if (record.config.presetName == from) record.copy(config = record.config.copy(presetName = to)) else record
        }
        if (globalConfig.presetName == from) globalConfig = globalConfig.copy(presetName = to)
        if (config.presetName == from) {
            config = config.copy(presetName = to)
            AudioEffectRuntime.publish(config)
        }
    }

    private fun resolveActive() {
        config = if (perDevice) devices[device.key]?.config ?: AudioEffectConfig.DEFAULT else globalConfig
        AudioEffectRuntime.publish(config)
    }

    private fun load(json: JSONObject) {
        perDevice = json.optBoolean("perDevice", true)
        globalConfig = AudioEffectConfig.fromJson(json.optJSONObject("global"))
        val deviceArray = json.optJSONArray("devices") ?: JSONArray()
        devices = (0 until deviceArray.length()).mapNotNull { index ->
            val item = deviceArray.optJSONObject(index) ?: return@mapNotNull null
            val key = item.optString("key").ifBlank { return@mapNotNull null }
            AudioEffectDeviceRecord(key, item.optString("label").ifBlank { key }, AudioEffectConfig.fromJson(item.optJSONObject("config")))
        }.associateBy { it.key }
        val presetArray = json.optJSONArray("presets") ?: JSONArray()
        userPresets = (0 until presetArray.length()).mapNotNull { index -> presetArray.optJSONObject(index)?.let(::presetFromJson) }
    }

    private fun persist() {
        if (deferPersist) {
            persistPending = true
            return
        }
        persistPending = false
        val json = JSONObject()
            .put("perDevice", perDevice)
            .put("global", globalConfig.toJson())
            .put("devices", JSONArray(devices.values.map { record ->
                JSONObject().put("key", record.key).put("label", record.label).put("config", record.config.toJson())
            }))
            .put("presets", JSONArray(userPresets.map(::presetToJson)))
        writer?.write(json.toString())
    }

    private fun presetToJson(preset: AudioEffectPreset): JSONObject {
        // 预设复用配置的序列化，只取均衡相关字段
        val config = AudioEffectConfig(mode = preset.mode, graphicGains = preset.graphicGains,
            parametricBands = preset.parametricBands, preampDb = preset.preampDb)
        return JSONObject().put("name", preset.name).put("config", config.toJson())
    }

    private fun presetFromJson(json: JSONObject): AudioEffectPreset? {
        val name = json.optString("name").trim().ifBlank { return null }
        val config = AudioEffectConfig.fromJson(json.optJSONObject("config"))
        return AudioEffectPreset(name, false, config.mode, config.graphicGains, config.parametricBands, config.preampDb)
    }

    private const val KEY_STATE = "state"
}

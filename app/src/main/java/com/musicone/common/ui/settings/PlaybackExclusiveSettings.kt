package com.musicone

/**
 * 自然过渡与 USB 独占输出互斥：打开一方时自动关闭另一方，两个开关都始终可点、不置灰。
 * 被关闭的一方走各自原有的关闭流程（USB 释放设备、自然过渡按关闭开关收尾）。
 */
internal fun setAutoMixEnabledExclusive(enabled: Boolean) {
    if (enabled && PlaybackOptions.usbLosslessOutput) PlaybackOptions.usbLossless(false)
    AutoMixPreferences.setEnabled(enabled)
}

internal fun setUsbLosslessOutputExclusive(enabled: Boolean) {
    if (enabled && AutoMixPreferences.enabledSnapshot) AutoMixPreferences.setEnabled(false)
    PlaybackOptions.usbLossless(enabled)
    if (enabled) UsbAudioPermissionCoordinator.prepareForAutomaticSelection()
}

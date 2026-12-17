package com.musicone

/** 方向判定保持为纯策略，系统监听与界面订阅只负责传入当前条件。 */
internal object PhonePlayerOrientationPolicy {
    fun isPhone(smallestScreenWidthDp: Int): Boolean = smallestScreenWidthDp in 1 until 600

    /** 关闭横屏播放页时始终竖屏。 */
    fun playerRotation(rotation: Int, disableLandscape: Boolean): Int = if (disableLandscape) 0 else rotation

    fun shouldListen(
        active: Boolean,
        systemAllowsRotation: Boolean,
        ignoreRotationLock: Boolean,
        canDetectOrientation: Boolean,
    ): Boolean = active && canDetectOrientation && (ignoreRotationLock || systemAllowsRotation)
}

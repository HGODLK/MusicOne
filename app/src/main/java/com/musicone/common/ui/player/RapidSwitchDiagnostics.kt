package com.musicone

/**
 * 连续切歌诊断：只在诊断包里记录判定、收束、歌词窗口交接与窗口运动的关键分支，
 * 用于定位“连切两首以上歌词流式滑动不触发”。公开包中 [MusicOneDiagnostics.enabled] 为常量 false，调用处整体剔除。
 */
internal object RapidSwitchDiagnostics {
    inline fun note(message: () -> String) = MusicOneDiagnostics.event("快切", message)

    /** 调用链（跳过本函数与直接调用者），用于找出是谁提前取消了连切识别。 */
    fun caller(): String = Throwable().stackTrace.drop(2).take(5)
        .joinToString(" ← ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
}

package com.musicone

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.lifecycle.withStarted
import androidx.lifecycle.ViewModelProvider

class MainActivity : ComponentActivity() {
    private val updates by lazy { ViewModelProvider(this)[AppUpdateViewModel::class.java] }
    private val phoneOrientation by lazy { PhoneActivityOrientationPolicy(this) }
    private val launchWindow by lazy { HomeLaunchWindow(this) }

    override fun onUserInteraction() {
        super.onUserInteraction()
        updates.finishOpening()
    }

    // ComponentActivity 将该平台回调标为库内 API，但 USB 独占音量键需要在 Compose 视图前优先处理。
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        UsbExclusiveVolumeKeys.dispatch(event) || super.dispatchKeyEvent(event)

    override fun onCreate(savedInstanceState: Bundle?) {
        // 清单里的 Launch 主题只用于系统启动窗口，Activity 自身仍用原主题。
        setTheme(R.style.Theme_MusicOne)
        super.onCreate(savedInstanceState)
        phoneOrientation.apply(resources.configuration)
        lifecycle.addObserver(AppUpdateLifecycle(updates))
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            // 三键导航透出应用背景；此开关不改变手势导航的透明效果。
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        ExperiencePreferences.initialize(this)
        if (savedInstanceState == null && com.musicone.stats.ListeningPreferences.needsOnboarding(this)) {
            com.musicone.stats.ListeningOverlays.showOnboarding()
        }
        launchWindow.prepare()
        PhonePlayerPreferences.initialize(this)
        AutoMixPreferences.initialize(this)
        MusicOneDiagnostics.attachWindow(this)
        val playerFrameRate = PlayerFrameRatePolicy()
        val lyricFrames = LyricFrameDriver()
        val displayClock = checkNotNull(AndroidUiDispatcher.Main[MonotonicFrameClock])
        val uiClock = AnimationFrameClock(displayClock, { playerFrameRate.resolve(ExperiencePreferences.options.uiAnimationFrameRate).fps })
        val lyricClock = AnimationFrameClock(displayClock,
            { playerFrameRate.resolveLyrics(ExperiencePreferences.options.lyricAnimationFrameRate) },
            { lifecycle.withStarted {} }, { time ->
                playerFrameRate.onLyricFrame(time)
                lyricFrames.onFrame(time)
            })
        val composition = window.decorView.createLifecycleAwareWindowRecomposer(
            MusicMotionDurationScale + uiClock, lifecycle)
        setContent(parent = composition) {
            CompositionLocalProvider(LocalLyricAnimationClock provides lyricClock,
                LocalLyricFrameDriver provides lyricFrames,
                LocalPlayerFrameRatePolicy provides playerFrameRate) {
                // 界面大小放在最外层，主题、播放页和音源页面都按同一密度排版。
                ProvideUiScale {
                    MusicOneTheme { com.musicone.stats.ListeningOverlayHost { AppUpdateHost(updates) { com.musicone.sourceintegration.SourceBootstrap { MusicOneApp() } } } }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // USB 独占模式绕过系统混音后，确保实体音量键还是调媒体音量（供软件增益读取）。
        setVolumeControlStream(AudioManager.STREAM_MUSIC)
    }

    override fun onStop() {
        super.onStop()
        launchWindow.syncTheme()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        phoneOrientation.apply(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) requestMusicDisplayRate()
    }
}

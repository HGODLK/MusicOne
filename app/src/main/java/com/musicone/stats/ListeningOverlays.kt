package com.musicone.stats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.musicone.HomeLaunchGate
import com.musicone.musicMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 盖在整个应用上的全屏页：首次启动介绍和回顾。任何页面都可以从这里请求播放。 */
internal object ListeningOverlays {
    var playTrack: ((com.musicone.MusicTrack) -> Unit)? = null
    var birthday by mutableStateOf<BirthdayStory?>(null)
    var birthdayLaunchStartMs by mutableStateOf<Float?>(null)
        private set
    var recapHandoffId by mutableStateOf<String?>(null)
        private set
    var recapLaunchStartMs by mutableStateOf<Float?>(null)
        private set
    var onboarding by mutableStateOf(false)
        private set
    /** 排队等待播放的回顾，一次只显示第一个。 */
    val recaps = mutableStateListOf<ListeningRecapRecord>()

    fun showOnboarding() { onboarding = true }
    fun showBirthday(story: BirthdayStory) {
        birthdayLaunchStartMs = if (!onboarding) HomeLaunchGate.process.claimStoryHandoff() else null
        birthday = story
        HomeLaunchGate.process.markBirthdayReady()
    }
    fun showRecap(record: ListeningRecapRecord) { if (recaps.none { it.id == record.id }) recaps += record }
    internal fun claimRecapHandoff(id: String) {
        if (!onboarding) {
            HomeLaunchGate.process.claimStoryHandoff()?.let { startMs ->
                recapHandoffId = id
                recapLaunchStartMs = startMs
            }
        }
        HomeLaunchGate.process.markRecapReady()
    }
    internal fun closeBirthday() {
        birthday = null
        birthdayLaunchStartMs = null
    }
    internal fun closeOnboarding() { onboarding = false }
    internal fun closeRecap() {
        val removed = recaps.firstOrNull()?.id
        if (recaps.isNotEmpty()) recaps.removeAt(0)
        if (removed != null && removed == recapHandoffId) {
            recapHandoffId = null
            recapLaunchStartMs = null
        }
    }
}

/** 包在应用最外层；每次回到前台检查一次有没有新回顾。 */
@Composable
internal fun ListeningOverlayHost(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val fresh = withContext(Dispatchers.IO) {
                runCatching { ListeningRecaps.refresh(ListeningStore.get(context), images = RecapImageStore.get(context)) }.getOrDefault(emptyList())
            }
            // 回到前台顺手补图，缺失的也再试一次；在后台协程里跑，不等它。
            RecapImageWorker.kick(context, foreground = true)
            if (fresh.isNotEmpty()) {
                HomeLaunchGate.process.markRecapFound()
                fresh.forEach(ListeningOverlays::showRecap)
            } else {
                HomeLaunchGate.process.markRecapReady()
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        content()
        val queued = ListeningOverlays.recaps.firstOrNull()
        // 回顾进场前先在后台把数据和图片准备好，动画期间只读内存。
        val repository = remember(context) { RecapRepository(context) }
        var prepared by remember { mutableStateOf<PreparedRecap?>(null) }
        LaunchedEffect(queued?.id) {
            val record = queued
            if (record == null) {
                prepared = null
                return@LaunchedEffect
            }
            val spec = RecapPrepareSpec(hero=960,heroCount=1,regular=360,wall=180)
            val ready = withContext(Dispatchers.IO) {
                val data = ListeningRecapData.from(record)
                runCatching { repository.prepare(data,spec) }.getOrElse { PreparedRecap(data,emptyMap()) }
            }
            ListeningOverlays.claimRecapHandoff(ready.data.id)
            prepared = ready
            if (ready.images.values.any { it == RecapImage.Loading }) {
                ListeningStore.get(context).revision.collect {
                    if (ready.images.values.any { it == RecapImage.Loading }) runCatching { repository.supplement(ready,spec) }
                }
            }
        }
        // 多条回顾连续播放时，等待下一条加载期间保留当前回顾，避免中间短暂露出首页。
        val recap = prepared?.takeIf { queued != null }
        // 首次启动介绍优先，看完再轮到回顾。
        val onboarding = ListeningOverlays.onboarding
        AnimatedVisibility(onboarding, enter = androidx.compose.animation.EnterTransition.None, exit = fadeOut(musicMotion(220))) {
            StoryScreen { finishOnboarding(context) }
        }
        val birthday = ListeningOverlays.birthday
        val birthdayHandoffMs = ListeningOverlays.birthdayLaunchStartMs
        AnimatedVisibility(
            !onboarding && birthday != null,
            enter = if (birthdayHandoffMs != null) androidx.compose.animation.EnterTransition.None else fadeIn(musicMotion(280)),
            exit = fadeOut(musicMotion(220)),
        ) {
            var retainedBirthday by remember { mutableStateOf(birthday) }
            if (birthday != null) SideEffect { retainedBirthday = birthday }
            val shown = birthday ?: retainedBirthday ?: return@AnimatedVisibility
            StoryScreen(
                birthday = shown,
                launchStartMs = birthdayHandoffMs ?: 0f,
                onPlayTrack = ListeningOverlays.playTrack,
            ) {
                context.getSharedPreferences("listening_stats",0).edit().putInt("birthday_shown",shown.date.year).apply()
                ListeningOverlays.closeBirthday()
            }
        }
        val recapHandoffMs = ListeningOverlays.recapLaunchStartMs.takeIf { recap?.data?.id == ListeningOverlays.recapHandoffId }
        AnimatedVisibility(
            !onboarding && birthday == null && recap != null,
            enter = if (recapHandoffMs != null) androidx.compose.animation.EnterTransition.None else fadeIn(musicMotion(280)),
            exit = fadeOut(musicMotion(220)),
        ) {
            // 退场动画期间保留旧回顾，避免内容中途变空。
            var retained by remember { mutableStateOf(recap) }
            if (recap != null) SideEffect { retained = recap }
            val shown = recap ?: retained ?: return@AnimatedVisibility
            val close: () -> Unit = {
                if (ListeningOverlays.recaps.firstOrNull()?.id == shown.data.id) ListeningOverlays.closeRecap()
                scope.launch(Dispatchers.IO) { runCatching { ListeningStore.get(context).markShown(shown.data.id) } }
            }
            androidx.compose.runtime.key(shown.data.id) {
                StoryScreen(recap = shown, launchStartMs = recapHandoffMs ?: 0f, onClose = close)
            }
        }
        if (com.musicone.BuildConfig.BUILD_TYPE == "debugRelease") StoryPreviewOverlay()
    }
}

private fun finishOnboarding(context: android.content.Context) {
    ListeningPreferences.finishOnboarding(context)
    ListeningOverlays.closeOnboarding()
}

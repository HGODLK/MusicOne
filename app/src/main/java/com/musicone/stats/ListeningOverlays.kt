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
import com.musicone.musicMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 盖在整个应用上的全屏页：首次启动介绍和回顾。任何页面都可以从这里请求播放。 */
internal object ListeningOverlays {
    var birthday by mutableStateOf<BirthdayStory?>(null)
    var onboarding by mutableStateOf(false)
        private set
    /** 排队等待播放的回顾，一次只显示第一个。 */
    val recaps = mutableStateListOf<ListeningRecapRecord>()

    fun showOnboarding() { onboarding = true }
    fun showRecap(record: ListeningRecapRecord) { if (recaps.none { it.id == record.id }) recaps += record }
    internal fun closeOnboarding() { onboarding = false }
    internal fun closeRecap() { if (recaps.isNotEmpty()) recaps.removeAt(0) }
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
            fresh.forEach(ListeningOverlays::showRecap)
        }
    }
    Box(Modifier.fillMaxSize()) {
        content()
        val queued = ListeningOverlays.recaps.firstOrNull()
        // 回顾进场前先在后台把数据和图片准备好，动画期间只读内存。
        val repository = remember(context) { RecapRepository(context) }
        var prepared by remember { mutableStateOf<PreparedRecap?>(null) }
        LaunchedEffect(queued?.id) {
            prepared = null
            val record = queued ?: return@LaunchedEffect
            val spec = RecapPrepareSpec(hero=960,heroCount=1,regular=360,wall=180)
            val ready = withContext(Dispatchers.IO) {
                val data = ListeningRecapData.from(record)
                runCatching { repository.prepare(data,spec) }.getOrElse { PreparedRecap(data,emptyMap()) }
            }
            prepared = ready
            if (ready.images.values.any { it == RecapImage.Loading }) {
                ListeningStore.get(context).revision.collect {
                    if (ready.images.values.any { it == RecapImage.Loading }) runCatching { repository.supplement(ready,spec) }
                }
            }
        }
        val recap = prepared?.takeIf { it.data.id == queued?.id }
        // 首次启动介绍优先，看完再轮到回顾。
        val onboarding = ListeningOverlays.onboarding
        AnimatedVisibility(onboarding, enter = androidx.compose.animation.EnterTransition.None, exit = fadeOut(musicMotion(220))) {
            StoryScreen { finishOnboarding(context) }
        }
        val birthday = ListeningOverlays.birthday
        if (!onboarding && birthday != null) {
            StoryScreen(birthday = birthday) {
                context.getSharedPreferences("listening_stats",0).edit().putInt("birthday_shown",birthday.date.year).apply()
                ListeningOverlays.birthday = null
            }
        }
        AnimatedVisibility(!onboarding && birthday == null && recap != null, enter = fadeIn(musicMotion(280)), exit = fadeOut(musicMotion(220))) {
            // 退场动画期间保留旧回顾，避免内容中途变空。
            var retained by remember { mutableStateOf(recap) }
            if (recap != null) SideEffect { retained = recap }
            val shown = recap ?: retained ?: return@AnimatedVisibility
            val close: () -> Unit = {
                if (ListeningOverlays.recaps.firstOrNull()?.id == shown.data.id) ListeningOverlays.closeRecap()
                scope.launch(Dispatchers.IO) { runCatching { ListeningStore.get(context).markShown(shown.data.id) } }
            }
            androidx.compose.runtime.key(shown.data.id) { StoryScreen(recap = shown, onClose = close) }
        }
        if (com.musicone.BuildConfig.BUILD_TYPE == "debugRelease") StoryPreviewOverlay()
    }
}

private fun finishOnboarding(context: android.content.Context) {
    ListeningPreferences.finishOnboarding(context)
    ListeningOverlays.closeOnboarding()
}

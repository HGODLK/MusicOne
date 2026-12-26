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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.musicone.HomeLaunchGate
import com.musicone.musicMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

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
    /** 今年还没看过的新年祝福；和上一年的年度回顾同时到时合成一段播放。 */
    var newYear by mutableStateOf<Int?>(null)
        private set
    var newYearLaunchStartMs by mutableStateOf<Float?>(null)
        private set
    /** 最近一次查完生日的日期，新年和回顾等当天查完才出现，生日总排在最前。 */
    var birthdayCheckedOn by mutableStateOf<LocalDate?>(null)
        private set
    /** 正在播放新年或回顾。 */
    var storyShowing by mutableStateOf(false)
        internal set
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
    fun finishBirthdayCheck(day: LocalDate) { birthdayCheckedOn = day }
    /** 等当天的生日查完，有生日就等它看完。 */
    internal suspend fun awaitBirthday() {
        snapshotFlow { birthday == null && birthdayCheckedOn == LocalDate.now() }.first { it }
    }
    fun showNewYear(year: Int) { newYear = year }
    internal fun claimNewYearHandoff() {
        newYearLaunchStartMs = if (!onboarding) HomeLaunchGate.process.claimStoryHandoff() else null
        HomeLaunchGate.process.markRecapReady()
    }
    internal fun closeNewYear() {
        newYear = null
        newYearLaunchStartMs = null
    }
    /** 这期回顾要不要带上新年祝福：只有刚过去那一年的年度回顾带。 */
    internal fun greetingFor(kind: String, period: String): Int? =
        newYear?.takeIf { kind == ListeningRecapKind.YEAR.id && period == (it - 1).toString() }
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

/** 包在应用最外层；每次回到前台检查一次有没有新年祝福和新回顾。顺序是首次介绍、生日、新年（连同年度）、其他回顾。 */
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
            val newYear = ListeningPreferences.pendingNewYear(context)
            if (newYear != null || fresh.isNotEmpty()) {
                HomeLaunchGate.process.markRecapFound()
                newYear?.let(ListeningOverlays::showNewYear)
                fresh.forEach(ListeningOverlays::showRecap)
            } else {
                HomeLaunchGate.process.markRecapReady()
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        content()
        val queued = ListeningOverlays.recaps.firstOrNull()
        // 没有年度回顾可接时，新年祝福单独播放。
        val aloneYear = ListeningOverlays.newYear?.takeIf { queued == null || ListeningOverlays.greetingFor(queued.kind, queued.period) == null }
        var greeting by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(aloneYear) {
            greeting = null
            if (aloneYear == null) return@LaunchedEffect
            ListeningOverlays.awaitBirthday()
            ListeningOverlays.claimNewYearHandoff()
            greeting = aloneYear
        }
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
            ListeningOverlays.awaitBirthday()
            // 单独的新年祝福还没看完时，回顾排在它后面。
            snapshotFlow { ListeningOverlays.newYear?.let { ListeningOverlays.greetingFor(record.kind, record.period) == it } ?: true }.first { it }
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
        val newYearHandoffMs = ListeningOverlays.newYearLaunchStartMs
        AnimatedVisibility(
            !onboarding && birthday == null && greeting != null,
            enter = if (newYearHandoffMs != null) androidx.compose.animation.EnterTransition.None else fadeIn(musicMotion(280)),
            exit = fadeOut(musicMotion(220)),
        ) {
            var retained by remember { mutableStateOf(greeting) }
            if (greeting != null) SideEffect { retained = greeting }
            val shown = greeting ?: retained ?: return@AnimatedVisibility
            StoryScreen(newYear = shown, launchStartMs = newYearHandoffMs ?: 0f) {
                ListeningPreferences.finishNewYear(context, shown)
                ListeningOverlays.closeNewYear()
            }
        }
        SideEffect { ListeningOverlays.storyShowing = greeting != null || recap != null }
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
            // 打开时定下带不带祝福，关闭后的退场画面不会中途变样。
            val newYear = remember(shown.data.id) { ListeningOverlays.greetingFor(shown.data.kind.id, shown.data.period) }
            val close: () -> Unit = {
                if (newYear != null) {
                    ListeningPreferences.finishNewYear(context, newYear)
                    ListeningOverlays.closeNewYear()
                }
                if (ListeningOverlays.recaps.firstOrNull()?.id == shown.data.id) ListeningOverlays.closeRecap()
                scope.launch(Dispatchers.IO) { runCatching { ListeningStore.get(context).markShown(shown.data.id) } }
            }
            androidx.compose.runtime.key(shown.data.id) {
                StoryScreen(recap = shown, newYear = newYear, launchStartMs = recapHandoffMs ?: 0f, onClose = close)
            }
        }
        if (com.musicone.BuildConfig.BUILD_TYPE == "debugRelease") StoryPreviewOverlay()
    }
}

private fun finishOnboarding(context: android.content.Context) {
    ListeningPreferences.finishOnboarding(context)
    ListeningOverlays.closeOnboarding()
}

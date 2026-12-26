package com.musicone.stats

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.musicone.*
import com.musicone.source.sdk.*
import com.musicone.sourceintegration.SourcePackageController
import com.musicone.sourceintegration.toMusicTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.random.Random

internal data class BirthdayStory(val date: LocalDate,val track: MusicTrack?,val bitmap: Bitmap?) {
    fun slide(scene: Scene): Slide {
        val stamp = "${date.monthValue} 月 ${date.dayOfMonth} 日　 /　"
        val wish = "新的一岁，愿你常见到想见的人。"
        return if (scene == Scene.CAKE) Slide(scene,stamp+"MusicOne","生日快乐","今天，想许个什么愿？",next="吹蜡烛")
        else if (track == null) Slide(scene,stamp+"MusicOne","生日快乐",wish,next="开始聆听")
        else Slide(scene,stamp+"来自「我喜欢」",track.title,
            listOf(track.artists,track.album).filter { it.isNotBlank() }.joinToString(" · ")+"\n"+wish,
            tiles=listOf(Tile(track.title)),action="▶ 播放这首歌",next="开始聆听")
    }
}

// 只从当前账号的收藏歌曲目录抽样，跨分页等概率，内存只留一首。
private suspend fun SourceCollections.randomFavorite(): MusicTrack? {
    val policy = SourceFetchPolicy.CACHE_FIRST
    val favorite = library(SourceLibrarySection.FAVORITE_TRACKS,SourceCursorRequest(policy=policy)).items.firstOrNull() ?: return null
    val detail = detail(favorite)
    var cursor: String? = null
    val seen = hashSetOf<String?>()
    var count = 0
    var chosen: SourceTrackDetails? = null
    do {
        val page = tracks(detail,SourceCursorRequest(cursor,limit=PLAYLIST_TRACK_PAGE_SIZE,policy=policy))
        for (item in page.items) if (Random.nextInt(++count)==0) chosen = item
        cursor = page.nextCursor
    } while (cursor != null && seen.add(cursor))
    return chosen?.toMusicTrack()
}

private suspend fun <T> optional(block: suspend () -> T?): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) { null }

@Composable
internal fun BirthdayObserver(primary: MusicSource, revision: Any, cached: MusicPlaylist?) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val library by rememberUpdatedState(cached)
    LaunchedEffect(primary,revision,lifecycle) {
        val controller = SourcePackageController.get(context)
        val prefs = context.getSharedPreferences("listening_stats",0)
        var checked: LocalDate? = null
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // 冷启动先等运行实例发布，避免查到空列表后一直睡到次日。
            controller.startup.first { !it.initializing }
            while (isActive) {
                val today = LocalDate.now()
                if (today != checked && prefs.getInt("birthday_shown",0) != today.year && ListeningOverlays.birthday == null) {
                    val fallback = library
                    var verified = false
                    val story = withContext(Dispatchers.IO) {
                        val entries = listOfNotNull(controller.running(primary.id)) + controller.available(SourceKind.MAIN) +
                            controller.available(SourceKind.SUPPLEMENTAL)
                        for (instance in entries.distinct()) {
                            val entry = instance.entry
                            val provider = entry as? SourceAccountBirthdayProvider ?: continue
                            val account = optional { entry.authentication?.currentAccount()?.account } ?: continue
                            val date = withTimeoutOrNull(5000) { optional { provider.birthday() } } ?: continue
                            verified = true
                            if (date.month != today.monthValue || date.day != today.dayOfMonth) break
                            // 确认今天是生日，通知启动动画先停在满亮态等待抽歌与封面准备完成。
                            HomeLaunchGate.process.markBirthdayFound()
                            val track = withTimeoutOrNull(10000) { optional { entry.collections?.randomFavorite() } }
                                ?: fallback?.tracks?.filter { it.source.id == entry.descriptor.id && it.sourceAccountId == account.id }?.randomOrNull()
                            val cover = withTimeoutOrNull(4000) { optional { ArtworkRepository.load(track?.artworkUrl) } }
                            return@withContext BirthdayStory(today,track,cover)
                        }
                        null
                    }
                    if (verified && story == null) checked = today
                    if (story != null && LocalDate.now()==today) {
                        // 新年和回顾会等生日查完再出现；只有用户自己先点开了往期回顾时，才等它关掉。
                        if (ListeningOverlays.storyShowing) {
                            HomeLaunchGate.process.markBirthdayReady()
                            ListeningOverlays.finishBirthdayCheck(today)
                            snapshotFlow { ListeningOverlays.storyShowing }.first { !it }
                        }
                        if (LocalDate.now()==today) ListeningOverlays.showBirthday(story)
                    } else {
                        HomeLaunchGate.process.markBirthdayReady()
                    }
                } else {
                    HomeLaunchGate.process.markBirthdayReady()
                }
                ListeningOverlays.finishBirthdayCheck(today)
                val now = ZonedDateTime.now()
                delay(java.time.Duration.between(now,today.plusDays(1).atStartOfDay(now.zone)).toMillis().coerceAtLeast(1000))
            }
        }
    }
}

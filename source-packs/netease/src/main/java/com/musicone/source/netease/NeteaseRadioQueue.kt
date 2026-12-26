package com.musicone.source.netease

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 一次“猜你喜欢”会话的歌曲队列：先放心动模式，放完接私人 FM；只听私人 FM 时跳过心动模式。
 * 宿主每次只取走需要的几首，超出的不会保留，所以每次给出一小段、只前进一首，
 * 重叠的部分由宿主按歌曲 ID 去重，这样任何一首都不会丢。
 */
internal class NeteaseRadioQueue(
    private val loadHeart: suspend (seedId: String?) -> List<NeteaseFmTrack>,
    private val loadFm: suspend () -> List<NeteaseFmTrack>,
    private val heartFailed: (Exception) -> Unit = {},
) {
    private val lock = Mutex()
    private val pool = mutableListOf<NeteaseFmTrack>()
    private val known = hashSetOf<String>()
    private var heartFirst: Boolean? = null
    private var heartDone = false
    private var heartSeed: String? = null
    private var scarceBatches = 0
    private var heartFailures = 0

    suspend fun window(offset: Int, heart: Boolean): List<NeteaseFmTrack> = lock.withLock {
        if (heart != heartFirst) switchTo(heart, offset)
        var heartBroken = false
        var emptyFm = 0
        while (pool.size < offset + WINDOW && emptyFm < MAX_EMPTY_FM) {
            if (!heartDone && !heartBroken) heartBroken = !fillHeart()
            else if (append(loadFm()) == 0) emptyFm++
        }
        // 走到这里说明私人 FM 能用，才算心动模式自己出错；断网时上面已经抛出，不计次，联网后还能继续心动模式。
        if (heartBroken && ++heartFailures >= MAX_HEART_FAILURES) heartDone = true
        pool.subList(offset.coerceAtMost(pool.size), (offset + WINDOW).coerceAtMost(pool.size)).toList()
    }

    /** 改了设置：还没给宿主的歌作废，后面按新设置取。 */
    private fun switchTo(heart: Boolean, offset: Int) {
        while (pool.size > offset) known.remove(pool.removeAt(pool.lastIndex).track.id)
        heartFirst = heart
        heartDone = !heart
        scarceBatches = 0
        heartFailures = 0
    }

    /** 取一批心动模式歌曲；接口出错返回 false，本次改用私人 FM 补上。 */
    private suspend fun fillHeart(): Boolean {
        val batch = try {
            loadHeart(heartSeed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NeteaseSecurityVerificationRequired) {
            throw error
        } catch (error: Exception) {
            if (error is NeteaseApiException && (error.apiCode == 301 || error.apiCode == 302)) throw error
            heartFailed(error)
            return false
        }
        heartFailures = 0
        val added = append(batch.filter { it.track.playable })
        batch.lastOrNull()?.let { heartSeed = it.track.remoteId() }
        // 心动模式的歌池有限，越往后新歌越少；连续两批都没几首新的就当作放完。
        scarceBatches = if (added < SCARCE_NEW_TRACKS) scarceBatches + 1 else 0
        if (batch.isEmpty() || scarceBatches >= MAX_SCARCE_BATCHES) heartDone = true
        return true
    }

    private fun append(tracks: List<NeteaseFmTrack>): Int =
        tracks.count { item -> known.add(item.track.id).also { if (it) pool += item } }

    companion object {
        /** 与宿主开电台时一次要的首数一致。 */
        const val WINDOW = 6
        const val SCARCE_NEW_TRACKS = 10
        const val MAX_SCARCE_BATCHES = 2
        const val MAX_HEART_FAILURES = 2
        const val MAX_EMPTY_FM = 3
    }
}

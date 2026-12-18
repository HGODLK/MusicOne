package com.musicone.source.netease

import com.musicone.source.sdk.SourceCursorRequest
import com.musicone.source.sdk.SourceOperationException
import com.musicone.source.sdk.SourcePage
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal const val NETEASE_OFFICIAL_RECOMMENDATION_LIMIT = 3

internal data class NeteaseHomeSong(
    val track: NeteaseTrack,
    val recommendationTitle: String = "",
)

internal sealed interface NeteaseHomeCard {
    val key: String

    data class Playlist(val playlist: NeteasePlaylist) : NeteaseHomeCard {
        override val key = "playlist:${playlist.remoteId()}"
    }

    data class Song(
        val track: NeteaseTrack,
        val recommendationTitle: String,
    ) : NeteaseHomeCard {
        override val key = "song:${track.remoteId()}"
    }

    data class SongGroup(
        val title: String,
        val tracks: List<NeteaseTrack>,
        val recommendationTitles: List<String> = emptyList(),
    ) : NeteaseHomeCard {
        override val key = "song-group:${tracks.joinToString(",") { it.remoteId() }}"
    }

    data class SongShelf(
        val shelfId: String,
        val title: String,
        val pages: List<List<NeteaseHomeSong>>,
        val recommendation: Boolean,
    ) : NeteaseHomeCard {
        override val key = if (recommendation) {
            "song-shelf:$shelfId:${title.trim().replace(Regex("\\s+"), " ")}"
        } else {
            "song-shelf:${shelfId.ifBlank { title }}:${pages.flatten().joinToString(",") { it.track.remoteId() }}"
        }
    }
}

internal data class NeteaseHomePage(
    val cards: List<NeteaseHomeCard>,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
)

internal data class NeteaseHomeBatch(
    val visible: List<NeteaseHomeCard>,
    val remaining: List<NeteaseHomeCard>,
    val finished: Boolean,
)

internal fun interface NeteaseHomePageLoader {
    suspend fun load(cursor: String?, first: Boolean): NeteaseHomePage
}

/** 按官方首页货架顺序读取推荐卡片，并维护当前游标对应的待展示卡池。 */
internal class NeteaseHomePager(private val loader: NeteaseHomePageLoader) {
    private var nextCursor: String? = null
    private var firstLoad = true
    private var endReached = false
    private var pool = emptyList<NeteaseHomeCard>()
    private val seenCards = mutableSetOf<String>()
    private val seenShelfPages = mutableMapOf<String, MutableSet<String>>()
    private val officialShelfKeys = linkedSetOf<String>()

    val finished: Boolean get() = endReached && pool.isEmpty()

    suspend fun next(size: Int): NeteaseHomeBatch {
        if (size <= 0) return NeteaseHomeBatch(emptyList(), pool, finished)
        var requests = 0
        while (pool.size < size && !endReached && requests < NETEASE_HOME_MAX_PROBES) {
            val page = loader.load(nextCursor, firstLoad)
            firstLoad = false
            requests++
            nextCursor = page.nextCursor
            endReached = !page.hasMore
            val unseen = unseenNeteaseHomeCards(page.cards)
            if (unseen.isNotEmpty()) pool = pool + unseen
            if (page.cards.isEmpty() && !page.hasMore) break
        }
        val visible = pool.take(size)
        pool = pool.drop(visible.size)
        val done = endReached && pool.isEmpty()
        if (visible.isEmpty()) {
            // 推荐流还没真正结束但连续探测没有新卡时，让宿主按可重试错误处理，避免空页把后续加载截断。
            throw SourceOperationException(
                "netease-home-empty",
                if (done) "网易云暂时没有更多推荐内容，轻触重试" else "暂未获得新的推荐内容，轻触继续加载",
                true,
            )
        }
        return NeteaseHomeBatch(visible, pool, done)
    }

    private fun unseenNeteaseHomeCards(cards: List<NeteaseHomeCard>): List<NeteaseHomeCard> {
        val combined = combineNeteaseHomeShelves(cards)
        val result = mutableListOf<NeteaseHomeCard>()
        for (card in combined) {
            if (card is NeteaseHomeCard.SongShelf && card.recommendation) {
                if (card.key !in officialShelfKeys && officialShelfKeys.size >= NETEASE_OFFICIAL_RECOMMENDATION_LIMIT) continue
                val pages = seenShelfPages.getOrPut(card.key) { hashSetOf() }
                val unseenPages = card.pages.filter { page ->
                    page.isNotEmpty() && page.joinToString("|") { it.track.remoteId() }.let(pages::add)
                }
                if (unseenPages.isEmpty()) continue
                officialShelfKeys += card.key
                result += if (unseenPages == card.pages) card else card.copy(pages = unseenPages)
            } else if (seenCards.add(card.key)) {
                result += card
            }
        }
        return result
    }
}

private fun combineNeteaseHomeShelves(cards: List<NeteaseHomeCard>): List<NeteaseHomeCard> {
    val result = mutableListOf<NeteaseHomeCard>()
    val shelfIndex = mutableMapOf<String, Int>()
    for (card in cards) {
        if (card !is NeteaseHomeCard.SongShelf || !card.recommendation) {
            result += card
            continue
        }
        val index = shelfIndex[card.key]
        if (index == null) {
            shelfIndex[card.key] = result.size
            result += card
            continue
        }
        val existing = result[index] as NeteaseHomeCard.SongShelf
        val seen = existing.pages.mapTo(hashSetOf()) { it.joinToString("|") { song -> song.track.remoteId() } }
        val pages = card.pages.filter { page ->
            page.isNotEmpty() && page.joinToString("|") { it.track.remoteId() }.let(seen::add)
        }
        if (pages.isNotEmpty()) result[index] = existing.copy(pages = existing.pages + pages)
    }
    return result
}

private const val NETEASE_HOME_MAX_PROBES = 3

/** 维护首页推荐流的 UUID 游标和待展示卡片池，刷新时通过空游标重建。 */
internal class NeteaseHomeFeed(private val newPager: () -> NeteaseHomePager) {
    private data class State(
        val credential: String,
        val pager: NeteaseHomePager,
        var sequence: Int = 0,
        var buffered: Boolean = false,
    )

    private val states = ConcurrentHashMap<String, State>()

    suspend fun next(request: SourceCursorRequest, credential: String): SourcePage<NeteaseHomeCard> {
        val first = request.cursor == null
        val token = request.cursor?.substringBefore(':') ?: UUID.randomUUID().toString()
        val state = if (first) State(credential, newPager()).also { states[token] = it }
        else states[token] ?: throw SourceOperationException("home-cursor-expired", "推荐分页已失效，请刷新", true)
        if (state.credential != credential) {
            throw SourceOperationException("home-account-changed", "推荐所属账号已变化，请刷新", true)
        }
        if (!first && request.cursor?.substringAfter(':')?.toIntOrNull() != state.sequence) {
            throw SourceOperationException("home-cursor-expired", "推荐分页已变化，请刷新", true)
        }
        val batch = state.pager.next(request.limit.coerceAtLeast(1))
        state.buffered = batch.remaining.isNotEmpty()
        state.sequence++
        val cursor = if (batch.finished) {
            states.remove(token)
            null
        } else "$token:${state.sequence}"
        return SourcePage(batch.visible, cursor)
    }

    fun hasBufferedItems(cursor: String): Boolean {
        val state = states[cursor.substringBefore(':')] ?: return false
        return cursor.substringAfter(':').toIntOrNull() == state.sequence && state.buffered
    }

    fun clear() = states.clear()
}

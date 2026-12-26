package com.musicone.source.netease

import com.musicone.source.sdk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 首页音乐流、货架展示语义与每日推荐。 */
internal class NeteaseHomeSections(private val session: NeteaseSession) {
    private val feed = NeteaseHomeFeed { NeteaseHomePager(NeteaseHomeFeedLoader(session)) }

    suspend fun home(request: SourceCursorRequest): SourcePage<SourceHomeSection> = withContext(Dispatchers.IO) {
        val owner = session.account?.userId
        val page = feed.next(request, session.credential())
        SourcePage(page.items.map { it.toSection(owner) }, page.nextCursor)
    }

    fun hasBufferedItems(cursor: String): Boolean = feed.hasBufferedItems(cursor)

    suspend fun dailyRecommendations(policy: SourceFetchPolicy): List<SourceTrackDetails> = withContext(Dispatchers.IO) {
        val account = session.account
        val cookie = session.credential()
        val vip = account?.hasVipAccess == true
        // 已登录时失败或空结果如实交给宿主保留上次内容，不用公共新歌冒充每日推荐。
        val values = if (cookie.isBlank()) session.api.publicRecommendedTracks(cookie, page = 0, limit = 50, hasVipAccess = vip)
            else session.api.dailyRecommendedTracks(cookie, vip)
        values.map { it.toDetails(account?.userId) }
    }

    fun presentation(section: SourceHomeSection): SourceHomePresentation = neteaseHomePresentation(section)

    fun clear() = feed.clear()

    private fun NeteaseHomeCard.toSection(owner: String?): SourceHomeSection = when (this) {
        is NeteaseHomeCard.Playlist -> SourceHomeSection(
            id = "netease-home-${key}",
            title = playlist.title,
            collections = listOf(playlist.toCollection(owner)),
            payload = SourcePayload("musicone.home-section", 1, JSONObject().put("layout", "collection-card").toString()),
        )
        is NeteaseHomeCard.Song -> SourceHomeSection(
            id = "netease-home-${key}",
            title = recommendationTitle.ifBlank { track.title },
            tracks = listOf(track.toDetails(owner)),
            payload = SourcePayload("musicone.home-section", 1, JSONObject().put("layout", "track-card").toString()),
        )
        is NeteaseHomeCard.SongGroup -> SourceHomeSection(
            id = "netease-home-${key}",
            title = title,
            tracks = tracks.map { it.toDetails(owner) },
            payload = SourcePayload("musicone.home-section", 1, JSONObject()
                .put("layout", "track-group")
                .put("recommendationTitles", JSONArray(recommendationTitles))
                .toString()),
        )
        is NeteaseHomeCard.SongShelf -> SourceHomeSection(
            id = "netease-home-shelf-$shelfId",
            title = title,
            tracks = pages.flatten().map { it.track.toDetails(owner) },
            payload = SourcePayload("musicone.home-section", 1, JSONObject()
                .put("layout", "track-shelf")
                .put("recommendation", recommendation)
                .put("pageSizes", JSONArray(pages.map { it.size }))
                .put("recommendationTitles", JSONArray(pages.flatten().map { it.recommendationTitle }))
                .toString()),
        )
    }
}

/** 首页货架声明跨页合并规则；官方推荐最多保留三条独立货架。 */
internal fun neteaseHomePresentation(section: SourceHomeSection): SourceHomePresentation {
    val payload = runCatching { JSONObject(section.payload.encoded) }.getOrNull()
    val shelf = section.payload.format == "musicone.home-section" && payload?.optString("layout") == "track-shelf"
    val official = shelf && payload.optBoolean("recommendation") == true
    return SourceHomePresentation(
        stableId = section.id,
        mergePages = shelf,
        recommendation = official,
        groupId = if (official) "netease-official-recommendations" else null,
        groupLimit = if (official) NETEASE_OFFICIAL_RECOMMENDATION_LIMIT else null,
    )
}

package com.musicone.source.netease

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 首页首屏读取网易云官方首页 block；首屏自带的分页耗尽后改走官方无限流接口继续加载。
 */
internal class NeteaseHomeFeedLoader(private val session: NeteaseSession) : NeteaseHomePageLoader {
    private var homepageCursor: String? = null
    private var homepageMore = false
    private var homepageRequested = false
    private var flowExhausted = false

    override suspend fun load(cursor: String?, first: Boolean): NeteaseHomePage = withContext(Dispatchers.IO) {
        if (first) {
            homepageCursor = null
            homepageMore = false
            homepageRequested = false
            flowExhausted = false
        }
        val cookie = session.credential()
        val vip = session.account?.hasVipAccess == true
        if (!homepageRequested) {
            val data = session.api.homepageBlocks(cookie, cursor = null, refresh = true)
            val parsed = parseNeteaseHomepage(data, vip)
            val page = if (!session.account?.userId.isNullOrBlank() && cookie.isNotBlank()) {
                val extra = supplementNeteaseOfficialShelves(
                    existing = parsed.cards,
                    loadNewSongs = { session.api.recommendedNewSongs(cookie, vip, NETEASE_HOME_SHELF_TRACK_LIMIT) },
                    loadHotChart = { session.api.chartTracks(NETEASE_HOT_CHART_ID, cookie, vip, NETEASE_HOME_SHELF_TRACK_LIMIT) },
                )
                parsed.copy(cards = parsed.cards + extra)
            } else parsed
            homepageRequested = true
            homepageCursor = page.nextCursor
            homepageMore = page.hasMore && page.nextCursor != null
            // 首屏之后还有无限流，不能因为首屏 hasMore=false 就结束整个推荐流。
            return@withContext page.copy(hasMore = true)
        }
        if (homepageMore && homepageCursor != null) {
            val data = session.api.homepageBlocks(cookie, cursor = homepageCursor, refresh = false)
            val page = parseNeteaseHomepage(data, vip)
            homepageCursor = page.nextCursor
            homepageMore = page.hasMore && page.nextCursor != null
            return@withContext page.copy(hasMore = true)
        }
        if (flowExhausted) return@withContext NeteaseHomePage(emptyList(), null, false)
        val page = parseNeteaseFlowPage(session.api.homepageFlow(cookie), vip)
        if (!page.hasMore) flowExhausted = true
        page
    }
}

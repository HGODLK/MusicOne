package com.musicone.source.netease

import org.json.JSONArray
import org.json.JSONObject

private const val NETEASE_HOME_PLAYLIST_LIMIT = 3
private const val NETEASE_HOME_COMMENT_LIMIT = 36
private const val NETEASE_HOME_SHELF_PAGE_SIZE = 3
internal const val NETEASE_HOME_SHELF_TRACK_LIMIT = 30
internal const val NETEASE_HOT_CHART_ID = "3778678"
internal const val NETEASE_NEW_SONG_SHELF_ID = "recommended-newsong"
internal const val NETEASE_HOT_CHART_SHELF_ID = "hot-chart-3778678"

/** 登录态首屏补出的推荐新歌货架：30 首按每页 3 首切成 10 页。 */
internal fun neteaseNewSongShelf(tracks: List<NeteaseTrack>): NeteaseHomeCard.SongShelf? =
    neteaseOfficialTrackShelf(NETEASE_NEW_SONG_SHELF_ID, "推荐新歌", tracks)

/** 登录态首屏补出的热歌榜货架：取热歌榜前 30 首，每页 3 首。 */
internal fun neteaseHotChartShelf(tracks: List<NeteaseTrack>): NeteaseHomeCard.SongShelf? =
    neteaseOfficialTrackShelf(NETEASE_HOT_CHART_SHELF_ID, "热歌榜", tracks)

private fun neteaseOfficialTrackShelf(shelfId: String, title: String, tracks: List<NeteaseTrack>): NeteaseHomeCard.SongShelf? {
    val pages = tracks.distinctBy(NeteaseTrack::remoteId)
        .take(NETEASE_HOME_SHELF_TRACK_LIMIT)
        .chunked(NETEASE_HOME_SHELF_PAGE_SIZE)
        // 和官方猜你喜欢货架一致，只保留完整的每页三首，尾部不足三首的不要。
        .filter { it.size == NETEASE_HOME_SHELF_PAGE_SIZE }
        .map { page -> page.map { NeteaseHomeSong(it) } }
    if (pages.isEmpty()) return null
    return NeteaseHomeCard.SongShelf(shelfId = shelfId, title = title, pages = pages, recommendation = true)
}

/**
 * 登录态 homepage/block/page 只返回 STYLE_RCMD 一个官方货架，这里用登录后可用的官方接口补上
 * 「推荐新歌」和「热歌榜」；官方货架总数仍受 NETEASE_OFFICIAL_RECOMMENDATION_LIMIT 约束。
 * 任一接口失败只少一个货架，不影响首屏其他内容。
 */
internal fun supplementNeteaseOfficialShelves(
    existing: List<NeteaseHomeCard>,
    loadNewSongs: () -> List<NeteaseTrack>,
    loadHotChart: () -> List<NeteaseTrack>,
): List<NeteaseHomeCard.SongShelf> {
    val shelves = existing.filterIsInstance<NeteaseHomeCard.SongShelf>()
    var remaining = NETEASE_OFFICIAL_RECOMMENDATION_LIMIT - shelves.count { it.recommendation }
    if (remaining <= 0) return emptyList()
    val ids = shelves.mapTo(hashSetOf()) { it.shelfId }
    val result = mutableListOf<NeteaseHomeCard.SongShelf>()
    val newSongIds = setOf(NETEASE_NEW_SONG_SHELF_ID, "newsong")
    if (remaining > 0 && ids.none(newSongIds::contains)) {
        runCatchingCancellable { loadNewSongs() }.getOrNull()?.let(::neteaseNewSongShelf)?.let { shelf ->
            if (remaining > 0) { result += shelf; remaining-- }
        }
    }
    if (remaining > 0 && NETEASE_HOT_CHART_SHELF_ID !in ids) {
        runCatchingCancellable { loadHotChart() }.getOrNull()?.let(::neteaseHotChartShelf)?.let { shelf ->
            if (remaining > 0) { result += shelf; remaining-- }
        }
    }
    return result
}

/** 解析网易云首页 block 数据，转换为宿主公共音乐流使用的卡片模型。 */
internal fun parseNeteaseHomepage(data: JSONObject, hasVipAccess: Boolean = false): NeteaseHomePage {
    val blocks = data.optJSONArray("blocks") ?: JSONArray()
    val shelves = mutableListOf<NeteaseHomeCard.SongShelf>()
    val playlists = mutableListOf<NeteaseHomeCard.Playlist>()
    for (index in 0 until blocks.length()) {
        val block = blocks.optJSONObject(index) ?: continue
        when (block.optString("blockCode")) {
            // 官方首屏里能凑成「每页三首」货架的三个区块：猜你喜欢、新歌、热评歌曲。
            "HOMEPAGE_BLOCK_STYLE_RCMD" -> shelves += parseStyleShelves(block, hasVipAccess)
            "HOMEPAGE_BLOCK_NEW_ALBUM_NEW_SONG" -> shelves += parseNewSongShelf(block, hasVipAccess)
            "HOMEPAGE_BLOCK_NEW_HOT_COMMENT" -> shelves += parseHotCommentShelf(block, hasVipAccess)
            // 只保留推荐歌单区块的少量歌单卡，避免首页顶部被歌单铺满。
            "HOMEPAGE_BLOCK_PLAYLIST_RCMD" -> playlists += parsePlaylistCards(block).take(NETEASE_HOME_PLAYLIST_LIMIT)
        }
    }
    val uniqueShelves = shelves.distinctBy(NeteaseHomeCard::key).take(NETEASE_OFFICIAL_RECOMMENDATION_LIMIT)
    val flow = interleaveNeteaseHomeFlow(
        playlists = playlists.distinctBy(NeteaseHomeCard::key).take(NETEASE_HOME_PLAYLIST_LIMIT),
        songs = emptyList(),
        groups = emptyList(),
    )
    val cursor = data.optString("cursor").takeIf(String::isNotBlank)
    return NeteaseHomePage(uniqueShelves + flow, cursor, data.optBoolean("hasMore", false))
}

/** 解析官方首页无限流接口返回的一批 resources；歌曲生成单曲卡，歌单资源生成歌单卡。 */
internal fun parseNeteaseFlowPage(data: JSONObject, hasVipAccess: Boolean = false): NeteaseHomePage {
    val cards = mutableListOf<NeteaseHomeCard>()
    for (resource in data.optJSONArray("resources").objects()) {
        if (resource.optString("resourceType").equals("PLAYLIST", ignoreCase = true)) {
            playlistFromFlowResource(resource)?.let(cards::add)
            continue
        }
        val track = songFromFlowResource(resource, hasVipAccess) ?: continue
        cards += NeteaseHomeCard.Song(track, cleanNeteaseHomeRecommendation(flowRecommendationTitle(resource, track)))
    }
    return NeteaseHomePage(
        cards = cards.distinctBy(NeteaseHomeCard::key),
        nextCursor = null,
        hasMore = data.optBoolean("hasMore", false),
    )
}

private fun parseStyleShelves(block: JSONObject, hasVipAccess: Boolean): List<NeteaseHomeCard.SongShelf> {
    val title = block.optJSONObject("uiElement")?.optJSONObject("subTitle")?.optString("title").orEmpty()
        .trim().ifBlank { "猜你喜欢" }
    val pages = block.optJSONArray("creatives").objects().mapNotNull { creative ->
        creative.optJSONArray("resources").objects()
            .mapNotNull { songFromHomeResource(it, hasVipAccess) }
            .distinctBy(NeteaseTrack::remoteId)
            .take(NETEASE_HOME_SHELF_PAGE_SIZE)
            // 官方推荐货架每页固定三首，不足三首的页不展示。
            .takeIf { it.size == NETEASE_HOME_SHELF_PAGE_SIZE }
            ?.map { NeteaseHomeSong(it) }
    }
    if (pages.isEmpty()) return emptyList()
    return listOf(NeteaseHomeCard.SongShelf(
        shelfId = "style-${title.stableHomeId()}",
        title = title,
        pages = pages,
        recommendation = true,
    ))
}

/**
 * 「新歌新碟」区块里只有「新歌」creative 带 songData（「新碟」「数字专辑」是专辑资源），
 * 把歌曲 creative 按每页三首收成一个货架。
 */
private fun parseNewSongShelf(block: JSONObject, hasVipAccess: Boolean): List<NeteaseHomeCard.SongShelf> {
    val creatives = block.optJSONArray("creatives").objects()
    val pages = creatives.mapNotNull { creative ->
        creative.optJSONArray("resources").objects()
            .mapNotNull { songFromHomeResource(it, hasVipAccess) }
            .distinctBy(NeteaseTrack::remoteId)
            .take(NETEASE_HOME_SHELF_PAGE_SIZE)
            .takeIf { it.size == NETEASE_HOME_SHELF_PAGE_SIZE }
            ?.map { NeteaseHomeSong(it) }
    }
    if (pages.isEmpty()) return emptyList()
    val creativeTitle = creatives.firstNotNullOfOrNull { creative ->
        creative.optJSONObject("uiElement")?.optJSONObject("mainTitle")?.optString("title").orEmpty()
            .trim().takeIf(String::isNotBlank)
    }
    val blockTitle = block.optJSONObject("uiElement")?.optJSONObject("subTitle")?.optString("title").orEmpty().trim()
    return listOf(NeteaseHomeCard.SongShelf(
        shelfId = "newsong",
        title = creativeTitle ?: blockTitle.ifBlank { "新歌" },
        pages = pages,
        recommendation = true,
    ))
}

/** 「热评歌曲」区块的 orpheus 资源带 songData 和评论文字，按歌曲去重后每页三首收成一个货架。 */
private fun parseHotCommentShelf(block: JSONObject, hasVipAccess: Boolean): List<NeteaseHomeCard.SongShelf> {
    val title = block.optJSONObject("uiElement")?.optJSONObject("subTitle")?.optString("title").orEmpty()
        .trim().ifBlank { "热评歌曲" }
    val songs = mutableListOf<NeteaseHomeSong>()
    val seen = hashSetOf<String>()
    for (creative in block.optJSONArray("creatives").objects()) {
        for (resource in creative.optJSONArray("resources").objects()) {
            val track = songFromHomeResource(resource, hasVipAccess) ?: continue
            if (!seen.add(track.remoteId())) continue
            val comment = resource.optJSONObject("uiElement")?.optJSONObject("mainTitle")
                ?.let { it.optString("titleDesc").ifBlank { it.optString("title") } }
                .orEmpty()
            songs += NeteaseHomeSong(track, cleanNeteaseHomeRecommendation(comment))
        }
    }
    val pages = songs.chunked(NETEASE_HOME_SHELF_PAGE_SIZE)
        .filter { it.size == NETEASE_HOME_SHELF_PAGE_SIZE }
    if (pages.isEmpty()) return emptyList()
    return listOf(NeteaseHomeCard.SongShelf(
        shelfId = "hotcomment",
        title = title,
        pages = pages,
        recommendation = true,
    ))
}

private fun parsePlaylistCards(block: JSONObject): List<NeteaseHomeCard.Playlist> {
    val blockTitle = block.optJSONObject("uiElement")?.optJSONObject("subTitle")?.optString("title").orEmpty()
        .trim().ifBlank { "网易云音乐推荐" }
    val result = mutableListOf<NeteaseHomeCard.Playlist>()
    for (creative in block.optJSONArray("creatives").objects()) {
        for (resource in creative.optJSONArray("resources").objects()) {
            val action = resource.optString("action").ifBlank { creative.optString("action") }
            val id = resource.optString("resourceId").takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                ?: Regex("/playlist/(\\d+)").find(action)?.groupValues?.getOrNull(1)
                ?: continue
            val resourceUi = resource.optJSONObject("uiElement") ?: creative.optJSONObject("uiElement")
            val title = resourceUi?.optJSONObject("mainTitle")?.optString("title").orEmpty()
                .trim().ifBlank { blockTitle }
            val tags = resourceUi?.optJSONArray("labelTexts")?.let { array ->
                (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf(String::isNotBlank) }
            }.orEmpty()
            val subtitle = tags.joinToString(" · ").ifBlank { blockTitle }
            val imageUrl = resourceUi?.optJSONObject("image")?.optString("imageUrl").orEmpty()
                .takeIf(String::isNotBlank)?.asNeteaseHttpsUrl()
            val colors = neteaseArtworkColors(id)
            result += NeteaseHomeCard.Playlist(NeteasePlaylist(
                id = "netease-$id", source = NeteaseOrigin.NETEASE, title = title,
                subtitle = subtitle, description = subtitle, count = 0,
                artworkStart = colors.first, artworkEnd = colors.second, artworkMark = title.take(1),
                tracks = emptyList(), artworkUrl = imageUrl,
            ))
        }
    }
    return result
}

internal fun interleaveNeteaseHomeFlow(
    playlists: List<NeteaseHomeCard.Playlist>,
    songs: List<NeteaseHomeCard.Song>,
    groups: List<NeteaseHomeCard.SongGroup>,
): List<NeteaseHomeCard> {
    val secondary = ArrayList<NeteaseHomeCard>()
    var songIndex = 0
    var groupIndex = 0
    while (songIndex < songs.size || groupIndex < groups.size) {
        if (songIndex < songs.size) secondary += songs[songIndex++]
        if (groupIndex < groups.size) secondary += groups[groupIndex++]
    }
    if (playlists.isEmpty()) return secondary
    if (secondary.isEmpty()) return playlists
    val result = ArrayList<NeteaseHomeCard>(playlists.size + secondary.size)
    var playlistIndex = 0
    var secondaryIndex = 0
    while (playlistIndex < playlists.size || secondaryIndex < secondary.size) {
        if (playlistIndex < playlists.size) result += playlists[playlistIndex++]
        if (secondaryIndex < secondary.size) result += secondary[secondaryIndex++]
    }
    return result
}

private fun songFromHomeResource(resource: JSONObject, hasVipAccess: Boolean): NeteaseTrack? {
    val ext = resource.optJSONObject("resourceExtInfo") ?: return null
    val song = ext.optJSONObject("songData") ?: ext.optJSONObject("song") ?: return null
    val privilege = ext.optJSONObject("songPrivilege") ?: song.optJSONObject("privilege")
    return runCatching { song.toMusicTrack(privilege, hasVipAccess) }.getOrNull()
}

/** 无限流 resource 的歌曲可能直接挂在 resource 上，也可能在 resourceInfoList 的子项里。 */
private fun songFromFlowResource(resource: JSONObject, hasVipAccess: Boolean): NeteaseTrack? {
    songFromFlowCandidate(resource, hasVipAccess)?.let { return it }
    for (child in resource.optJSONArray("resourceInfoList").objects()) {
        songFromFlowCandidate(child, hasVipAccess)?.let { return it }
    }
    return null
}

private fun songFromFlowCandidate(value: JSONObject, hasVipAccess: Boolean): NeteaseTrack? {
    val ext = value.optJSONObject("resourceExtInfo")
    val song = value.optJSONObject("songData") ?: value.optJSONObject("song")
        ?: ext?.optJSONObject("songData") ?: ext?.optJSONObject("song") ?: return null
    val privilege = value.optJSONObject("songPrivilege")
        ?: value.optJSONObject("privilege")
        ?: ext?.optJSONObject("songPrivilege")
        ?: song.optJSONObject("privilege")
    return runCatching { song.toMusicTrack(privilege, hasVipAccess) }.getOrNull()
}

/** 无限流资源的标题大多是歌名/歌手名，与歌曲卡本身重复时不再当作推荐语。 */
private fun flowRecommendationTitle(resource: JSONObject, track: NeteaseTrack): String {
    val main = resource.optJSONObject("mainTitle")?.optString("title").orEmpty().trim()
    val sub = resource.optJSONObject("subTitle")?.optString("title").orEmpty().trim()
    val candidate = listOf(main, sub).firstOrNull { value ->
        value.isNotBlank() && !value.equals(track.title, ignoreCase = true) && !value.equals(track.artists, ignoreCase = true)
    }
    if (candidate != null) return candidate
    val uiMain = resource.optJSONObject("uiElement")?.optJSONObject("mainTitle")
    return uiMain?.optString("titleDesc").orEmpty().ifBlank { uiMain?.optString("title").orEmpty() }
}

/** 无限流里的 PLAYLIST 资源是歌单推荐卡：resourceId 为歌单 ID，主标题为歌单名。 */
private fun playlistFromFlowResource(resource: JSONObject): NeteaseHomeCard.Playlist? {
    val id = resource.optString("resourceId").takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: return null
    val title = resource.optJSONObject("mainTitle")?.optString("title").orEmpty().trim().ifBlank { "网易云歌单" }
    val subtitle = resource.optJSONObject("subTitle")?.optString("title").orEmpty().trim()
    val colors = neteaseArtworkColors(id)
    val artworkUrl = resource.optString("coverImageUrl").takeIf(String::isNotBlank)?.asNeteaseHttpsUrl()
    return NeteaseHomeCard.Playlist(NeteasePlaylist(
        id = "netease-$id", source = NeteaseOrigin.NETEASE, title = title,
        subtitle = subtitle.ifBlank { "网易云音乐推荐" },
        description = subtitle.ifBlank { "来自网易云音乐的歌单" },
        count = 0, artworkStart = colors.first, artworkEnd = colors.second, artworkMark = title.take(1),
        tracks = emptyList(), artworkUrl = artworkUrl,
    ))
}

private fun cleanNeteaseHomeRecommendation(value: String): String {
    val cleaned = value.trim().trim('"', '“', '”', '「', '」', ' ')
    if (cleaned.isBlank()) return ""
    return if (cleaned.length > NETEASE_HOME_COMMENT_LIMIT) cleaned.take(NETEASE_HOME_COMMENT_LIMIT) + "…" else cleaned
}

private fun JSONArray?.objects(): List<JSONObject> = buildList {
    val array = this@objects ?: return@buildList
    for (index in 0 until array.length()) array.optJSONObject(index)?.let(::add)
}

private fun String.stableHomeId(): String = Integer.toHexString(hashCode())

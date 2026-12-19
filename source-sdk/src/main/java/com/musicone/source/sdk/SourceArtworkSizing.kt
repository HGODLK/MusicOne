package com.musicone.source.sdk

/** 图片所属的实体种类。 */
object SourceArtworkKind {
    const val TRACK = "track"
    const val ALBUM = "album"
    const val ARTIST = "artist"
}

/**
 * 按目标尺寸取图的请求：宿主只说明要多大，地址怎么改由音源自己决定。
 * url 是音源之前给过的原图地址；reference 是对应实体（歌曲图可能为空）。
 * minSide 是期望的最短边像素，音源给不到就给它能给的最大尺寸。
 */
data class SourceArtworkRequest(
    val kind: String,
    val url: String?,
    val reference: SourceEntityRef? = null,
    val minSide: Int,
)

/**
 * 可选能力：由 SourceEntry 实现。宿主运行时检查入口是否实现此接口，旧音源包不实现时直接使用原图。
 * 只新增此接口，不给 SourceEntry 增加抽象方法，保证旧音源包二进制兼容。
 * 实现应当只做地址换算或轻量查询，不要下载图片；给不出更合适的图时返回 null。
 */
interface SourceArtworkSizing {
    suspend fun artwork(request: SourceArtworkRequest): SourceArtwork?
}

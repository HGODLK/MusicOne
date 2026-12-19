package com.musicone.source.qq

import com.musicone.source.sdk.*

/** QQ 音乐图片地址换算：只替换图片地址里的尺寸段，不下载图片、不发起网络请求。 */
internal object QqArtworkSizing : SourceArtworkSizing {
    // 实测 y.gtimg.cn/music/photo_new 仅支持这 9 个边长档位，最大 1500；其余尺寸返回 404。
    private val TIERS = intArrayOf(90, 120, 150, 180, 300, 500, 800, 1200, 1500)
    private val PHOTO_URL = Regex(
        """^https://y\.gtimg\.cn/music/photo_new/(T00[12])R\d+x\d+M000([^/?#]+)\.jpg(?:\?([^#]*))?(?:#(.*))?$""",
        RegexOption.IGNORE_CASE,
    )

    override suspend fun artwork(request: SourceArtworkRequest): SourceArtwork? {
        val url = request.url?.trim().orEmpty()
        if (url.isNotBlank()) return convert(url, pickSize(request.minSide))?.let(::SourceArtwork)
        val reference = request.reference ?: return null
        val type = when (reference.kind) {
            SourceArtworkKind.ARTIST -> "T001"
            SourceArtworkKind.ALBUM -> "T002"
            else -> return null
        }
        val id = qqMid(reference)
        if (!isSafeMid(id)) return null
        val size = pickSize(request.minSide)
        return SourceArtwork("https://y.gtimg.cn/music/photo_new/${type}R${size}x${size}M000$id.jpg")
    }

    internal fun pickSize(minSide: Int): Int = TIERS.firstOrNull { it >= minSide } ?: TIERS.last()

    private fun convert(url: String, size: Int): String? {
        val normalized = normalizeHttps(url) ?: return null
        val match = PHOTO_URL.matchEntire(normalized) ?: return null
        val type = match.groupValues[1].uppercase()
        val mid = match.groupValues[2]
        if (!isSafeMid(mid)) return null
        val query = match.groups[3]?.value?.let { "?$it" }.orEmpty()
        val fragment = match.groups[4]?.value?.let { "#$it" }.orEmpty()
        return "https://y.gtimg.cn/music/photo_new/${type}R${size}x${size}M000$mid.jpg$query$fragment"
    }

    private fun normalizeHttps(url: String): String? = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("https://", true) -> "https://" + url.substring(8)
        url.startsWith("http://", true) -> "https://" + url.substring(7)
        else -> null
    }

    private fun qqMid(reference: SourceEntityRef): String {
        var value = reference.id.trim()
        if (reference.kind == SourceArtworkKind.ALBUM) {
            for (prefix in listOf("qq-album-", "qq:album:", "com.musicone.source.qq:album:")) {
                if (value.startsWith(prefix)) {
                    value = value.removePrefix(prefix).trim()
                    break
                }
            }
        }
        return value
    }

    private fun isSafeMid(mid: String): Boolean = mid.isNotBlank() &&
        mid.none { it.isWhitespace() || it in "/?#&" } && mid != "." && mid != ".."
}
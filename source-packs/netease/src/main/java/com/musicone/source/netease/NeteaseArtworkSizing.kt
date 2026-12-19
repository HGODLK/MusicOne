package com.musicone.source.netease

import com.musicone.source.sdk.*

/** 网易云图片地址换算：改写 ?param=宽y高；不下载图片、不发起网络请求。 */
internal object NeteaseArtworkSizing : SourceArtworkSizing {
    // 实测 p1/p2/p3/p4 支持这些档位；常见原图最大 2048，超过 2048 由服务端回落到原图。
    private val TIERS = intArrayOf(100, 150, 200, 300, 400, 500, 600, 800, 1000, 1080, 1200, 1500, 2000, 2048)
    private val IMAGE_HOSTS = setOf("p1.music.126.net", "p2.music.126.net", "p3.music.126.net", "p4.music.126.net")

    override suspend fun artwork(request: SourceArtworkRequest): SourceArtwork? {
        val url = request.url?.trim().orEmpty()
        if (url.isBlank()) return null
        return convert(url, pickSize(request.minSide))?.let(::SourceArtwork)
    }

    internal fun pickSize(minSide: Int): Int = TIERS.firstOrNull { it >= minSide } ?: TIERS.last()

    private fun convert(url: String, size: Int): String? {
        val parsed = parseHttps(url) ?: return null
        if (parsed.host !in IMAGE_HOSTS) return null
        if (parsed.path.isBlank() || parsed.path == "/") return null
        val query = replaceParam(parsed.query, "param=${size}y${size}")
        return "https://${parsed.host}${parsed.path}?$query${parsed.fragment}"
    }

    private data class ParsedUrl(val host: String, val path: String, val query: String, val fragment: String)

    private fun parseHttps(url: String): ParsedUrl? {
        val normalized = when {
            url.startsWith("//") -> "https:$url"
            url.startsWith("https://", true) -> "https://" + url.substring(8)
            url.startsWith("http://", true) -> "https://" + url.substring(7)
            else -> return null
        }
        val rest = normalized.removePrefix("https://")
        val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        if (authority.contains('@')) return null
        val host = authority.substringBefore(':').lowercase()
        val tail = rest.substring(authorityEnd)
        val fragmentAt = tail.indexOf('#')
        val fragment = if (fragmentAt >= 0) tail.substring(fragmentAt) else ""
        val beforeFragment = if (fragmentAt >= 0) tail.substring(0, fragmentAt) else tail
        val queryAt = beforeFragment.indexOf('?')
        val query = if (queryAt >= 0) beforeFragment.substring(queryAt + 1) else ""
        val path = if (queryAt >= 0) beforeFragment.substring(0, queryAt) else beforeFragment
        return ParsedUrl(host, path, query, fragment)
    }

    private fun replaceParam(rawQuery: String, param: String): String {
        val parts = if (rawQuery.isEmpty()) mutableListOf() else rawQuery.split("&").toMutableList()
        var replaced = false
        val updated = parts.map { part ->
            if (part.substringBefore('=').equals("param", true)) {
                replaced = true
                param
            } else part
        }.toMutableList()
        if (!replaced) updated.add(param)
        return updated.joinToString("&")
    }
}
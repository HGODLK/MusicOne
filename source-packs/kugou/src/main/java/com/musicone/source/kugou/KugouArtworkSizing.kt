package com.musicone.source.kugou

import com.musicone.source.sdk.*

/** 酷狗图片地址换算：替换路径里的尺寸段，不下载图片、不发起网络请求。 */
internal object KugouArtworkSizing : SourceArtworkSizing {
    // 实测 imge.kugou.com 与 singerimg.kugou.com 均支持这些档位；服务端最大有效尺寸为 4096，再大可能回落到 480 占位图。
    private val TIERS = intArrayOf(150, 240, 300, 480, 500, 800, 1080, 1500, 2000, 4096)
    private val IMAGE_HOSTS = setOf("imge.kugou.com", "singerimg.kugou.com")

    override suspend fun artwork(request: SourceArtworkRequest): SourceArtwork? {
        val url = request.url?.trim().orEmpty()
        if (url.isBlank()) return null
        return convert(url, pickSize(request.minSide))?.let(::SourceArtwork)
    }

    internal fun pickSize(minSide: Int): Int = TIERS.firstOrNull { it >= minSide } ?: TIERS.last()

    private fun convert(url: String, size: Int): String? {
        val parsed = parseHttps(url) ?: return null
        if (parsed.host !in IMAGE_HOSTS) return null
        val parts = parsed.path.removePrefix("/").split("/").toMutableList()
        if (parsed.path.isBlank() || parsed.path == "/") return null
        val sizeIndex = when {
            parsed.host == "imge.kugou.com" && parts.getOrNull(0).equals("stdmusic", true) -> 1
            parsed.host == "singerimg.kugou.com" && parts.getOrNull(0).equals("uploadpic", true) &&
                parts.getOrNull(1).equals("softhead", true) -> 2
            else -> 0
        }
        val current = parts.getOrNull(sizeIndex) ?: return null
        if (!current.equals("{size}", true) && (current.toIntOrNull() ?: 0) <= 0) return null
        if (parts.size <= sizeIndex + 1 || parts[sizeIndex + 1].isBlank()) return null
        parts[sizeIndex] = size.toString()
        val path = "/" + parts.joinToString("/")
        return "https://${parsed.host}$path${parsed.query}${parsed.fragment}"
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
        val query = if (queryAt >= 0) beforeFragment.substring(queryAt) else ""
        val path = if (queryAt >= 0) beforeFragment.substring(0, queryAt) else beforeFragment
        return ParsedUrl(host, path, query, fragment)
    }
}
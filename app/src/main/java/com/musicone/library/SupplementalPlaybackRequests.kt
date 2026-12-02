package com.musicone

import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import java.util.Collections

/** 按解析出来的具体 URL 记录专属请求头和缓存 key，不动全局 HTTP 工厂配置。 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object SupplementalPlaybackRequests {
    private data class Request(val headers: Map<String, String>, val key: String)
    // 超出上限时淘汰最久没用到的；原来从 ConcurrentHashMap 里随手删一条，可能正好删掉正在播的地址，
    // 之后到期时间、快速恢复资料都查不到。正在播的地址每次读取都会被刷新到最近，不会先被淘汰。
    private val requests = recentMap<Request>()
    private val resources = recentMap<PlaybackSource>()
    fun resource(url: String): PlaybackSource? = resources[url]
    fun remember(source: PlaybackSource) { resources[source.url] = source }
    fun register(url: String, headers: Map<String, String>, cacheKey: String) {
        requests[url] = Request(headers.toMap(), cacheKey)
    }

    private fun <V> recentMap(): MutableMap<String, V> = Collections.synchronizedMap(
        object : LinkedHashMap<String, V>(64, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean = size > MAX_ENTRIES
        })

    private const val MAX_ENTRIES = 512
    fun cacheKey(url: String): String? = requests[url]?.key
    fun factory(upstream: DataSource.Factory): DataSource.Factory = ResolvingDataSource.Factory(upstream) { spec ->
        requests[spec.uri.toString()]?.let { request ->
            if (spec.uri.scheme in listOf("http", "https")) MusicDiskCache.available()?.activeKey = request.key
            spec.buildUpon().setHttpRequestHeaders(spec.httpRequestHeaders + request.headers).setKey(request.key).build()
        } ?: spec
    }
}

package com.musicone

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener

/**
 * 播放链路的 HTTP 数据源：长度未知时从文件中间往后读，正好读到末尾的请求会被服务器回 416。
 * Media3 只在 416 带回 `Content-Range: bytes 星号/总长` 且总长等于请求位置时才当作读完；QQ 的 CDN 不带总长，
 * 于是整首播放失败（自然过渡交接后报 416 中断，分析解码读到末尾也撞到同一错误）。
 * 这里把不带总长的这种 416 当作已读到末尾；带了总长却对不上的 416 照常报错。
 * 这一层在磁盘缓存下面，判成读完时缓存会把请求位置记成这首歌的总长；所以之前任何一次响应透露过真实总长的，
 * 416 位置对不上就照常报错（交给播放失败重新取源），不能把缓存记短。
 * 只用于播放与自然过渡分析；手动下载、整首预取仍必须以服务端总长判断是否下完，不能用这一层。
 */
@OptIn(UnstableApi::class)
internal fun endOfFileTolerantFactory(upstream: DataSource.Factory): DataSource.Factory =
    DataSource.Factory { EndOfFileTolerantDataSource(upstream.createDataSource()) }

@OptIn(UnstableApi::class)
internal class EndOfFileTolerantDataSource(
    private val source: DataSource,
    private val knownLengths: KnownContentLengths = KnownContentLengths.shared,
) : DataSource {
    /** 非空表示本次打开已判定为读到末尾，不再读上游。 */
    private var endUri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) = source.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        endUri = null
        val identity = contentIdentity(dataSpec)
        val opened = try {
            source.open(dataSpec)
        } catch (error: HttpDataSource.InvalidResponseCodeException) {
            if (!isEndOfFileResponse(error.responseCode, dataSpec.position, dataSpec.length, error.headerFields,
                    knownLengths[identity])) throw error
            endUri = dataSpec.uri
            return 0L
        }
        responseTotalLength(dataSpec.position, dataSpec.length, opened, source.responseHeaders)
            ?.let { knownLengths[identity] = it }
        return opened
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        if (endUri != null) C.RESULT_END_OF_INPUT else source.read(buffer, offset, length)

    override fun getUri(): Uri? = endUri ?: source.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (endUri != null) emptyMap() else source.responseHeaders

    override fun close() {
        endUri = null
        source.close()
    }
}

/**
 * 从文件中间往后、长度未知的请求遇到 416，且服务器没给总长（给了就交回 Media3 自己判断）。
 * [knownTotal] 是之前响应透露过的真实总长：已知且对不上请求位置时，说明不是读到末尾，照常报错。
 */
internal fun isEndOfFileResponse(responseCode: Int, position: Long, length: Long, headers: Map<out String?, List<String>>,
                                 knownTotal: Long? = null): Boolean {
    if (responseCode != 416 || position <= 0L || length != C.LENGTH_UNSET.toLong()) return false
    if (knownTotal != null && knownTotal != position) return false
    val total = contentRangeTotal(headers) ?: return true
    return total == position
}

/**
 * 一次成功响应透露的文件总长：优先取 `Content-Range` 里的总长；
 * 从头读、不限长度的请求，返回的长度就是总长。都拿不到时为 null。
 */
internal fun responseTotalLength(position: Long, requestedLength: Long, opened: Long, headers: Map<out String?, List<String>>): Long? {
    contentRangeTotal(headers)?.let { return it }
    val unset = C.LENGTH_UNSET.toLong()
    return opened.takeIf { position == 0L && requestedLength == unset && it != unset && it > 0L }
}

private fun contentRangeTotal(headers: Map<out String?, List<String>>): Long? =
    headers.entries.firstOrNull { it.key?.equals("Content-Range", ignoreCase = true) == true }
        ?.value?.firstOrNull()?.substringAfterLast('/')?.trim()?.toLongOrNull()?.takeIf { it > 0L }

/** 同一首歌的标识：经过磁盘缓存的请求带缓存键（换票后地址变了也不变），没有就用去掉参数的地址。 */
@OptIn(UnstableApi::class)
private fun contentIdentity(dataSpec: DataSpec): String =
    dataSpec.key ?: dataSpec.uri.buildUpon().clearQuery().fragment(null).build().toString()

/** 记住最近各首歌响应里出现过的真实总长，只放内存，按最近使用淘汰。 */
internal class KnownContentLengths(private val capacity: Int = 256) {
    private val lengths = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > capacity
    }

    @Synchronized operator fun get(identity: String): Long? = lengths[identity]
    @Synchronized operator fun set(identity: String, total: Long) { lengths[identity] = total }

    companion object {
        val shared = KnownContentLengths()
    }
}

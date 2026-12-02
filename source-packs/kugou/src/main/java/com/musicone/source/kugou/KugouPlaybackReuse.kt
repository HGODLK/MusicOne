package com.musicone.source.kugou

import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * 同一账号、同一首歌、同一档位的取源请求：同时到达的合并成一次，成功结果在 [REUSE_WINDOW_MS] 内直接复用。
 * 预加载、音质列表、可播检查经常前后脚各取一次同一首，每次都要换票再探测文件。
 * 已探测过的结果可以给不要求探测的请求用，反过来不行；失败不缓存，播放出错恢复时由调用方绕过复用。
 */
internal class KugouPlaybackReuse(private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val source: PlaybackSource, val inspected: Boolean)
    private val recent = object : LinkedHashMap<String, Entry>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > MAX_ENTRIES
    }
    private val running = HashMap<String, CompletableFuture<PlaybackSource>>()

    fun obtain(key: String, inspectMedia: Boolean, reuse: Boolean, load: () -> PlaybackSource): PlaybackSource {
        if (!reuse) return load().also { store(key, it, inspectMedia) }
        val runningKey = "$key|$inspectMedia"
        while (true) {
            var owner = false
            val future = synchronized(this) {
                recent[key]?.takeIf { (it.inspected || !inspectMedia) && clock() - it.source.fetchedAtMs < REUSE_WINDOW_MS }
                    ?.let { return it.source }
                running[runningKey] ?: CompletableFuture<PlaybackSource>().also { running[runningKey] = it; owner = true }
            }
            if (owner) {
                val value = try { load() } catch (error: Throwable) {
                    synchronized(this) { running.remove(runningKey) }
                    future.completeExceptionally(error)
                    throw error
                }
                synchronized(this) { running.remove(runningKey) }
                store(key, value, inspectMedia)
                future.complete(value)
                return value
            }
            try { return future.get() } catch (error: ExecutionException) {
                val cause = error.cause ?: error
                // 发起方自己被取消了，结果不代表这次请求，换自己重新取
                if (cause is CancellationException) continue
                throw cause
            }
        }
    }

    /** 切换或退出账号时清空，旧账号的票据不能给新账号用。 */
    @Synchronized fun clear() { recent.clear() }

    @Synchronized private fun store(key: String, source: PlaybackSource, inspected: Boolean) {
        val previous = recent[key]
        // 不探测的新结果不覆盖仍有效的已探测结果
        if (!inspected && previous?.inspected == true && clock() - previous.source.fetchedAtMs < REUSE_WINDOW_MS) return
        recent[key] = Entry(source, inspected)
    }

    companion object {
        // 宿主按真实取票时间算 18 分钟有效期，复用 10 分钟内的票据，交出去后仍至少有 8 分钟可用
        const val REUSE_WINDOW_MS = 10 * 60_000L
        private const val MAX_ENTRIES = 128
    }
}

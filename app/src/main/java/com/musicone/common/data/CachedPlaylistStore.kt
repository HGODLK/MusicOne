package com.musicone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.Writer
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** 保存歌单目录，离线重启也能浏览缓存状态。 */
internal class CachedPlaylistStore(context: Context) {
    private val files = CachedPlaylistFiles.get(context)
    fun namespaces(): List<String> = files.namespaces()
    fun read(namespace: String): List<MusicPlaylist> = files.read(namespace)
    fun save(namespace: String, playlists: List<MusicPlaylist>) = files.save(namespace, playlists)
}

/**
 * 每个账号/分区一个文件：改一处只重写它自己，不再把所有歌单（大歌单时有十几 MB）塞进同一份偏好整份重写，
 * 原始 JSON 也不再常驻偏好内存；进程内共用一份解析结果，写盘放到单独线程按命名空间合并。
 */
private class CachedPlaylistFiles(context: Context) {
    private val directory = File(context.filesDir, "cached_playlists")
    private val parsed = mutableMapOf<String, List<MusicPlaylist>>()
    private val pending = linkedMapOf<String, List<MusicPlaylist>>()
    private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "cached-playlists").apply { isDaemon = true } }

    init { migrateLegacy(context) }

    @Synchronized fun namespaces(): List<String> =
        (directory.listFiles().orEmpty().mapNotNull { decodeName(it.name) } + pending.keys).distinct()

    @Synchronized fun read(namespace: String): List<MusicPlaylist> {
        parsed[namespace]?.let { return it }
        val file = file(namespace)
        val result = if (!file.baseFile.exists()) emptyList() else runCatching {
            JSONArray(String(file.readFully(), Charsets.UTF_8)).jsonObjects().map { it.toStoredPlaylist() }
        }.getOrDefault(emptyList())
        parsed[namespace] = result
        return result
    }

    @Synchronized fun save(namespace: String, playlists: List<MusicPlaylist>) {
        if (parsed[namespace] == playlists && namespace !in pending) return
        parsed[namespace] = playlists
        val scheduled = pending.isNotEmpty()
        pending[namespace] = playlists
        if (!scheduled) writer.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val next = synchronized(this) {
                val entry = pending.entries.firstOrNull() ?: return
                pending.remove(entry.key)
                entry.key to entry.value
            }
            runCatching { write(next.first, next.second) }
        }
    }

    private fun write(namespace: String, playlists: List<MusicPlaylist>) {
        directory.mkdirs()
        val file = file(namespace)
        val output = file.startWrite()
        try {
            val text = output.bufferedWriter(Charsets.UTF_8)
            text.write("[")
            playlists.forEachIndexed { index, playlist ->
                if (index > 0) text.write(",")
                writeStoredPlaylist(text, playlist)
            }
            text.write("]")
            text.flush()
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    /** 旧版全部存在 cached_playlists 偏好里：逐项原样搬到文件后删除旧键，只迁移一次。 */
    private fun migrateLegacy(context: Context) {
        val preferences = context.getSharedPreferences(LEGACY_PREFERENCES, Context.MODE_PRIVATE)
        val legacy = preferences.all.filterKeys { it.startsWith(LEGACY_PREFIX) }
        if (legacy.isEmpty()) return
        directory.mkdirs()
        val editor = preferences.edit()
        legacy.forEach { (key, value) ->
            val namespace = key.removePrefix(LEGACY_PREFIX)
            val file = file(namespace)
            val moved = file.baseFile.exists() || runCatching {
                val output = file.startWrite()
                try { output.write((value as? String ?: "[]").toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
                catch (error: Exception) { file.failWrite(output); throw error }
            }.isSuccess
            if (moved) editor.remove(key)
        }
        editor.commit()
    }

    private fun file(namespace: String) = AtomicFile(File(directory, encodeName(namespace)))

    companion object {
        private const val LEGACY_PREFERENCES = "cached_playlists"
        private const val LEGACY_PREFIX = "account_directory_v2:"
        private const val SUFFIX = ".json"
        @Volatile private var instance: CachedPlaylistFiles? = null
        fun get(context: Context): CachedPlaylistFiles = instance ?: synchronized(this) {
            instance ?: CachedPlaylistFiles(context.applicationContext).also { instance = it }
        }

        // 命名空间里有冒号等字符，文件名用 UTF-8 十六进制，可原样还原
        private fun encodeName(namespace: String) =
            namespace.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) } + SUFFIX

        private fun decodeName(name: String): String? {
            if (!name.endsWith(SUFFIX)) return null
            val hex = name.removeSuffix(SUFFIX)
            if (hex.isEmpty() || hex.length % 2 != 0) return null
            return runCatching { ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
                .toString(Charsets.UTF_8) }.getOrNull()
        }
    }
}

/** 逐首写出歌单里的歌曲，不在内存里拼整份歌单字符串。 */
private fun writeStoredPlaylist(text: Writer, playlist: MusicPlaylist) {
    val head = playlist.copy(tracks = emptyList()).toStoredPlaylistJson().apply { remove("tracks") }.toString()
    text.write(head, 0, head.length - 1)
    text.write(""","tracks":[""")
    playlist.tracks.forEachIndexed { index, track ->
        if (index > 0) text.write(",")
        text.write(track.toStoredTrackJson().toString())
    }
    text.write("]}")
}

/** 单个歌单的存储格式，目录存储与歌单详情缓存共用。 */
internal fun JSONObject.toStoredPlaylist(): MusicPlaylist {
    val value = this
    return MusicPlaylist(value.getString("id"), value.optString("sourceId").takeIf(String::isNotBlank)?.let(MusicSource::fromId)
                    ?: MusicSource.valueOf(value.getString("source")),
                    value.getString("title"), value.optString("subtitle"), value.optString("description"), value.optInt("count"),
                    value.optLong("start"), value.optLong("end"), value.optString("mark"),
                    value.optJSONArray("tracks").jsonObjects().mapNotNull { it.toStoredTrack() },
                    value.optString("artwork").takeIf(String::isNotBlank),
                    isOwned = value.optBoolean("owned"), isPlatformFavorites = value.optBoolean("platformFavorites"),
                    providerData = value.storedProviderData().toMutableMap().apply {
                        // 兼容旧版 directory 字段，原样塞进 providerData 交给对应音源包自己处理。
                        if ("qqDirectoryId" !in this && value.optLong("directory") > 0L) {
                            put("qqDirectoryId", value.optLong("directory").toString())
                        }
                        // 兼容最早期的专辑缓存，按旧 ID 前缀补上通用的 album 标记。
                        if (value.optString("id").startsWith("qq-album-")) {
                            put("templateEntityKind", "album")
                            put("templateEntityId", value.optString("id").removePrefix("qq-album-"))
                        }
                    }, sourceAccountId = value.optString("accountId").takeIf { it.isNotBlank() && it != "null" },
                    remoteKey = value.optString("remoteKey"))
}

internal fun MusicPlaylist.toStoredPlaylistJson(): JSONObject {
    val playlist = this
    return JSONObject().put("id", playlist.id).put("source", playlist.source.name).put("sourceId", playlist.source.id)
                .put("accountId", playlist.sourceAccountId).put("remoteKey", playlist.remoteKey)
                .put("title", playlist.title).put("subtitle", playlist.subtitle).put("count", playlist.count)
                .put("description", playlist.description).put("owned", playlist.isOwned)
                .put("platformFavorites", playlist.isPlatformFavorites)
                .put("start", playlist.artworkStart).put("end", playlist.artworkEnd).put("mark", playlist.artworkMark)
                .put("artwork", playlist.artworkUrl.orEmpty()).put("providerData", JSONObject(playlist.providerData))
                .put("tracks", JSONArray().apply { playlist.tracks.forEach { put(it.toStoredTrackJson()) } })
}

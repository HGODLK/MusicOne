package com.musicone

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class MusicArchivePreview(val uri: Uri, val data: JSONObject, val manifest: JSONObject) {
    val containsAudio get() = manifest.optBoolean("audio")
    val songs get() = data.optJSONArray("songs")?.length() ?: 0
    val playlists get() = data.optJSONArray("playlists")?.length() ?: 0
}

/** 归档携带音乐库、简短音乐偏好和用户选择的本地文件，不打包登录态与播放缓存。 */
internal class MusicLibraryArchive(private val context: Context, private val store: MusicLibraryStore) {
    suspend fun export(uri: Uri, options: ArchiveOptions) = withContext(Dispatchers.IO) {
        val includeAudio = options.audio
        val staged = if (options.direct) null else File(context.cacheDir, "msco-export-${UUID.randomUUID()}.zip")
        try {
            store.refresh()
            val localTracks = store.state.value.tracks.filter { it.source == MusicSource.LOCAL }
            val data = JSONObject()
            val db = store.database()
            db.inTransaction {
                listOf("songs", "playlists", "members", "folders", "locations").forEach { table ->
                    val rows = JSONArray()
                    db.rawQuery("SELECT * FROM $table", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            val row = JSONObject()
                            cursor.columnNames.forEachIndexed { index, name ->
                                val value: Any = if (cursor.isNull(index)) JSONObject.NULL else when (cursor.getType(index)) {
                                    android.database.Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                                    else -> cursor.getString(index)
                                }
                                row.put(name, value)
                            }
                            rows.put(row)
                        }
                    }
                    data.put(table, rows)
                }
            }
            val songs = data.getJSONArray("songs")
            val attachments = linkedSetOf<String>()
            data.put("aiMemory", AiMusicMemoryStore.get(context).export())
            for (i in 0 until songs.length()) {
                val row = songs.getJSONObject(i)
                val track = JSONObject(row.getString("data"))
                if (includeAudio && track.optString("source") == MusicSource.LOCAL.name) track.put("localUri", "msco:audio/${row.getString("id")}.audio")
                track.optString("artworkUrl").takeIf { it.contains(store.assets.absolutePath) }?.let { track.put("artworkUrl", archiveAsset(it, attachments)) }
                row.put("data", track.toString())
                for (column in listOf("artwork_override", "lyric_path", "default_lyric_path")) row.optString(column).takeIf { !row.isNull(column) && it.isNotBlank() }
                    ?.let { row.put(column, archiveAsset(it, attachments)) }
            }
            val destination = staged?.outputStream() ?: context.contentResolver.openOutputStream(uri, "wt")
                ?: error("无法写入导出文件")
            ZipOutputStream(destination.buffered()).use { zip ->
                zip.entry("manifest.json", JSONObject().put("format", "msco").put("version", 1).put("audio", includeAudio)
                    .put("completeMarker", true).put("listening", options.listening).put("players", options.players).toString().byteInputStream())
                zip.entry("library.json", data.toString().byteInputStream())
                zip.writeExtras(context, options)
                // 只带本次音乐库实际引用的附件，避免旧封面、已替换的歌词随每轮迁移膨胀。
                for (relative in attachments) {
                    currentCoroutineContext().ensureActive()
                    File(store.assets, relative).inputStream().use { zip.entry(relative, it) }
                }
                if (includeAudio) for (track in localTracks) {
                    currentCoroutineContext().ensureActive()
                    context.contentResolver.openInputStream(Uri.parse(track.localUri))?.use { zip.entry("audio/${track.id}.audio", it) }
                        ?: error("无法读取「${track.title}」，导出未完成")
                }
                zip.entry("complete", "msco".byteInputStream())
            }
            if (staged != null) context.contentResolver.openOutputStream(uri, "wt")?.use { output -> staged.inputStream().use { copy(it, output) } } ?: error("无法写入导出文件")
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            throw error
        } finally { staged?.delete() }
    }

    suspend fun preview(uri: Uri): MusicArchivePreview = withContext(Dispatchers.IO) {
        var manifest: JSONObject? = null
        var data: JSONObject? = null
        readEntries(uri) { name, input ->
            when (name) {
                "manifest.json" -> manifest = JSONObject(input.bufferedReader().readText())
                "library.json" -> data = JSONObject(input.bufferedReader().readText())
            }
            manifest == null || data == null
        }
        val header = requireNotNull(manifest) { "归档缺少清单" }
        require(header.optString("format") == "msco" && header.optInt("version") == 1) { "不支持此归档版本" }
        val library = requireNotNull(data) { "归档缺少音乐库" }
        library.getJSONArray("songs")
        library.getJSONArray("playlists")
        library.optJSONObject("aiMemory")?.let { memory ->
            require(memory.optInt("version") == 1 && memory.opt("preferences") is String) { "归档中的音乐偏好格式无效" }
        }
        MusicArchivePreview(uri, library, header)
    }

    private suspend fun readEntries(uri: Uri, visit: suspend (String, InputStream) -> Boolean) {
        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取归档")
        readArchiveEntries(input, visit)
    }

    suspend fun merge(preview: MusicArchivePreview, audioDirectory: Uri? = null, reuse: Boolean = true) = withContext(Dispatchers.IO) {
        val extras = File(context.cacheDir, "msco-extras-${UUID.randomUUID()}")
        val imported = mutableListOf<File>()
        val external = mutableListOf<Uri>()
        val assets = mutableMapOf<String, String>()
        var committed = false
        val operation = currentCoroutineContext()
        try {
            val existingAudio = if (reuse && audioDirectory == null) store.state.value.tracks
                .filter { it.source == MusicSource.LOCAL && it.localUri.isNotBlank() && it.playable }
                .associate { "audio/${it.id}.audio" to it.localUri } else emptyMap()
            val verified = hashSetOf<String>()
            readEntries(preview.uri) { relative, input ->
                val directory = relative.substringBefore('/')
                val name = relative.substringAfterLast('/')
                when {
                    relative == "complete" -> {
                        require("msco".all { input.read() == it.code } && input.read() == -1)
                        verified += relative
                    }
                    relative == "library.json" || relative == "manifest.json" -> {
                        val expected = if (relative == "library.json") preview.data else preview.manifest
                        require(JSONObject(input.bufferedReader().readText()).toString() == expected.toString()) { "归档已更改，请重新选择" }
                        verified += relative
                    }
                    (preview.manifest.optBoolean("listening") && relative in listOf("listening/sessions.jsonl", "listening/recaps.jsonl")) ||
                        (preview.manifest.optBoolean("players") && directory == "players" && name.endsWith(".mscs") && relative == "players/$name") -> {
                        val file = File(extras, relative)
                        file.parentFile?.mkdirs()
                        file.outputStream().use { copy(input, it) }
                    }
                    directory in listOf("artwork", "lyrics") || (directory == "audio" && preview.containsAudio) -> {
                        val original = existingAudio[relative]?.takeIf { uri ->
                            runCatching { context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.read() >= 0 } }.getOrNull() == true
                        }
                        assets["msco:$relative"] = when {
                            original != null -> original
                            directory == "audio" && audioDirectory != null -> {
                                val parent = DocumentsContract.buildDocumentUriUsingTree(audioDirectory, DocumentsContract.getTreeDocumentId(audioDirectory))
                                val document = DocumentsContract.createDocument(context.contentResolver, parent, "application/octet-stream", name)
                                    ?: error("无法创建音频文件")
                                external += document
                                context.contentResolver.openOutputStream(document)?.use { copy(input, it) } ?: error("无法写入音频文件")
                                document.toString()
                            }
                            else -> {
                                val suffix = name.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,12}")) }
                                val target = File(store.assets, "$directory/${UUID.randomUUID()}" + (suffix?.let { ".$it" } ?: ""))
                                imported += target
                                target.parentFile?.mkdirs()
                                target.outputStream().use { copy(input, it) }
                                if (directory == "lyrics") target.absolutePath else Uri.fromFile(target).toString()
                            }
                        }
                    }
                }
                true
            }
            require("library.json" in verified && "manifest.json" in verified &&
                (!preview.manifest.optBoolean("completeMarker") || "complete" in verified)) { "归档不完整" }
            if (preview.manifest.optBoolean("listening")) {
                require(listOf("sessions", "recaps").all { File(extras, "listening/$it.jsonl").isFile })
            }
            validatePlayerArchives(extras)
            store.importTransaction(onCommitted = { committed = true }) { db ->
                val songs = preview.data.optJSONArray("songs") ?: JSONArray()
                for (i in 0 until songs.length()) {
                    operation.ensureActive()
                    val row = songs.getJSONObject(i)
                    val data = JSONObject(row.getString("data"))
                    for (key in listOf("localUri", "artworkUrl")) assets[data.optString(key)]?.let { data.put(key, it) }
                    val incoming = data.toStoredTrack() ?: error("归档包含无效歌曲身份")
                    val existing = db.song(incoming.id)
                    val track = when {
                        incoming.source == MusicSource.LOCAL && preview.containsAudio -> incoming.copy(
                            localUri = assets["msco:audio/${incoming.id}.audio"] ?: error("归档缺少「${incoming.title}」的音频文件"),
                            playable = true, unavailableReason = null,
                        )
                        incoming.source == MusicSource.LOCAL && existing != null && !preview.containsAudio ->
                            incoming.copy(localUri = existing.localUri, playable = existing.playable, unavailableReason = existing.unavailableReason)
                        incoming.source == MusicSource.LOCAL && existing == null && !preview.containsAudio ->
                            incoming.copy(localUri = "", playable = false, unavailableReason = "尚未在此设备关联音频文件")
                        else -> incoming
                    }
                    db.upsertSong(track)
                    if (existing == null) {
                        db.update("songs", ContentValues().apply {
                            for (column in listOf("title_override", "artist_override", "album_override", "artwork_override", "lyric_path", "default_lyric_path")) {
                                if (!row.isNull(column)) put(column, assets[row.optString(column)] ?: row.optString(column))
                            }
                            put("lyric_offset", row.optLong("lyric_offset"))
                        }, "id=?", arrayOf(track.id))
                    } else {
                        assets[row.optString("default_lyric_path")]?.let { path ->
                            db.update("songs", ContentValues().apply { put("default_lyric_path", path) }, "id=?", arrayOf(track.id))
                        }
                    }
                }
                val lists = preview.data.optJSONArray("playlists") ?: JSONArray()
                for (i in 0 until lists.length()) {
                    operation.ensureActive()
                    val row = lists.getJSONObject(i)
                    require(row.getString("id").startsWith("library-")) { "歌单身份无效" }
                    db.insertWithOnConflict("playlists", null, row.values().apply {
                        if (!row.isNull("remote_folder") && row.optString("source_id").isBlank()) {
                            put("source_id", "com.musicone.source.bilibili")
                            put("source_account", row.optString("owner"))
                            put("source_collection", row.optLong("remote_folder").toString())
                        }
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
                val members = preview.data.optJSONArray("members") ?: JSONArray()
                for (i in 0 until members.length()) {
                    operation.ensureActive()
                    val row = members.getJSONObject(i)
                    db.insertWithOnConflict("members", null, row.values().apply {
                        put("position", db.nextPosition(row.getString("playlist_id")))
                        if (!row.has("added_at")) put("added_at", i.toLong() + 1)
                        // 兼容旧版归档里的平台字段，导入时转成通用的 source_member 字段，保留之前挑好的分P。
                        if (row.optInt("remote_member") != 0 && row.optString("source_member").isBlank()) {
                            db.song(row.getString("song_id"))?.providerData?.get("bilibiliBvid")
                                ?.takeIf(String::isNotBlank)?.let { put("source_member", it) }
                        }
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
                val folders = preview.data.optJSONArray("folders") ?: JSONArray()
                for (i in 0 until folders.length()) db.insertWithOnConflict("folders", null, folders.getJSONObject(i).values(), SQLiteDatabase.CONFLICT_IGNORE)
                val locations = preview.data.optJSONArray("locations") ?: JSONArray()
                for (i in 0 until locations.length()) {
                    operation.ensureActive()
                    val row = locations.getJSONObject(i)
                    val id = row.getString("song_id")
                    val track = db.song(id)
                    db.insertWithOnConflict("locations", null, row.values().apply {
                        if (preview.containsAudio && track?.localUri?.isNotBlank() == true) put("uri", track.localUri)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            restoreExtras(context, extras)
            // 曲库事务提交后恢复偏好，兼容不含此字段的旧归档。
            withContext(NonCancellable) { AiMusicMemoryStore.get(context).restore(preview.data.optJSONObject("aiMemory")) }
        } catch (error: Exception) {
            if (!committed) {
                imported.forEach(File::delete)
                external.forEach { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
            }
            if (committed && error !is kotlinx.coroutines.CancellationException) throw ArchivePartialImport(error)
            throw error
        } finally { extras.deleteRecursively() }
    }

    private fun archiveAsset(value: String, attachments: MutableSet<String>): String {
        val file = if (value.startsWith("file:")) File(Uri.parse(value).path.orEmpty()) else File(value)
        if (!file.canonicalPath.startsWith(store.assets.canonicalPath + File.separator)) return value
        val path = file.canonicalFile.relativeTo(store.assets.canonicalFile).invariantSeparatorsPath
        if (!file.isFile || path.substringBefore('/') !in listOf("artwork", "lyrics")) return value
        attachments += path
        return "msco:$path"
    }
    private suspend fun ZipOutputStream.entry(name: String, input: InputStream) { putNextEntry(ZipEntry(name)); copy(input, this); closeEntry() }
    private suspend fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) { currentCoroutineContext().ensureActive(); val size = input.read(buffer); if (size < 0) break; output.write(buffer, 0, size) }
    }
}

private fun JSONObject.values() = ContentValues().also { values -> keys().forEach { key ->
    when (val value = get(key)) { JSONObject.NULL -> values.putNull(key); is Number -> values.put(key, value.toLong()); else -> values.put(key, value.toString()) }
} }

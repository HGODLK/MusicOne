package com.musicone.playerstyle

import android.content.Context
import com.musicone.CustomFontLinkTarget
import com.musicone.CustomFontRemoteAsset
import com.musicone.PlatformApiException
import com.musicone.PlatformHttp
import com.musicone.downloadCustomFontToTemp
import com.musicone.formatFontFileSize
import com.musicone.sha256Of
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID

// 存储目录内的固定命名：每个方案由一份 ZIP 归档与一份清单元信息组成，清单文件用于不加载资源即可列出方案。
private const val MSCS_STORE_DIR_NAME = "mscs"
private const val MSCS_ARCHIVE_SUFFIX = ".mscs"
private const val MSCS_MANIFEST_SUFFIX = ".json"
private const val MSCS_QUARANTINE_DIR_NAME = "quarantine"
private const val MSCS_TEMP_SUFFIX = ".tmp"

/** 方案 id 必须与清单校验使用同一套安全字符规则，避免拼出越界文件名。 */
internal fun isSafeMscsId(id: String): Boolean = MSCS_SAFE_ID.matches(id)

/** 方案资源路径复用归档层的相对路径规则，禁止绝对路径与目录穿越。 */
internal fun isSafeMscsAssetPath(path: String): Boolean =
    runCatching { requireValidMscsAssetPath(path) }.isSuccess

/**
 * MSCS 播放器布局包的独立文件存储。
 *
 * 每个方案保存为 `{id}.mscs` 归档与 `{id}.json` 清单元信息：
 * - 写入先落临时文件再改名替换，覆盖或中途失败不会破坏旧包；
 * - `list` 只读取清单元信息，不解析归档、不常驻任何资源字节；
 * - 损坏或缺失配套归档的条目移入 `quarantine` 子目录隔离；
 * - 所有方法均为同步阻塞调用，调用方需自行切到后台线程。
 */
internal class MscsStore private constructor(
    private val context: Context?,
    private val rootDir: File,
) {
    constructor(context: Context) : this(
        context.applicationContext ?: context,
        File((context.applicationContext ?: context).filesDir, MSCS_STORE_DIR_NAME),
    )

    /** 仅测试可直接指定存储目录；生产路径始终通过 [Context] 构造。 */
    constructor(rootDirectory: File) : this(null, rootDirectory)

    /** 只返回各方案的清单对象，不读取归档资源，也不在内存中保留资源副本。 */
    fun list(): List<JSONObject> = synchronized(storeLock) {
        if (!rootDir.isDirectory) return@synchronized emptyList()
        val entries = rootDir.listFiles().orEmpty()
        entries.filter { it.isFile && it.name.endsWith(MSCS_TEMP_SUFFIX) }.forEach { it.delete() }
        var changed = false
        val manifests = ArrayList<JSONObject>()
        entries.filter { it.isFile && it.name.endsWith(MSCS_MANIFEST_SUFFIX) }.forEach { meta ->
            val id = meta.name.removeSuffix(MSCS_MANIFEST_SUFFIX)
            if (!isSafeMscsId(id)) {
                if (quarantine(meta)) changed = true
                return@forEach
            }
            val manifest = if (meta.length() <= MSCS_MAX_MANIFEST_BYTES) {
                runCatching { JSONObject(meta.readText()) }.getOrNull()
            } else {
                null
            }
            val archive = archiveFile(id)
            if (manifest == null || manifest.opt("id") != id || !looksLikeCompleteArchive(archive)) {
                if (quarantineEntry(meta, archive)) changed = true
                return@forEach
            }
            manifests += manifest
        }
        // 没有清单元信息的归档要么是中断写入的半成品，要么是外部放入的坏包，隔离后不再参与列表。
        entries.filter { it.isFile && it.name.endsWith(MSCS_ARCHIVE_SUFFIX) }.forEach { archive ->
            val id = archive.name.removeSuffix(MSCS_ARCHIVE_SUFFIX)
            if (!metaFile(id).isFile && quarantine(archive)) changed = true
        }
        if (changed) bumpRevision()
        manifests.sortWith(
            compareBy<JSONObject>(
                { (it.opt("name") as? String).orEmpty().lowercase(Locale.ROOT) },
                { it.optString("id") },
            ),
        )
        manifests
    }

    /** 按 id 读取完整方案包；归档损坏或内容与 id 不一致时隔离并抛出异常。 */
    fun load(id: String): MscsPackage = synchronized(storeLock) {
        val safeId = requireSafeId(id)
        val file = archiveFile(safeId)
        if (!file.isFile) throw IllegalStateException("方案不存在：$safeId")
        val pack = try {
            FileInputStream(file).buffered().use { input -> MscsArchive.read(input) }
        } catch (error: MscsContentException) {
            // 归档完整、只是内容这一版认不出来时原样留着，更新应用或重新导入即可恢复。
            val name = runCatching { JSONObject(metaFile(safeId).readText()).optString("name") }.getOrNull()?.ifBlank { null } ?: safeId
            throw IllegalStateException("「$name」读取失败：${error.message}", error)
        } catch (error: Exception) {
            isolatePackage(safeId)
            throw IllegalStateException("方案包已损坏，已隔离：$safeId", error)
        }
        val loadedId = pack.manifest.opt("id") as? String
        if (loadedId != safeId || !pack.assets.keys.all(::isSafeMscsAssetPath)) {
            isolatePackage(safeId)
            throw IllegalStateException("方案包内容与标识不一致，已隔离：$safeId")
        }
        // 归档可读但元信息缺失/过期时顺手修复，随后列表即可看到该方案。
        syncManifestSidecar(safeId, pack.manifest)
        pack
    }

    /**
     * 保存方案并返回 id。
     * [asCopy] 为 false 时按清单 id 覆盖旧包；为 true 时生成安全的新 id 并把名称更新为副本名。
     */
    fun save(pack: MscsPackage, asCopy: Boolean = false): String = synchronized(storeLock) {
        val sourceManifest = pack.manifest
        val sourceId = requireSafeId((sourceManifest.opt("id") as? String).orEmpty())
        requireSafeAssets(pack.assets)
        val id: String
        val manifest: JSONObject
        if (asCopy) {
            id = generateCopyId()
            manifest = deepCopyMscsJson(sourceManifest).apply {
                put("id", id)
                put("name", copyDisplayName(sourceManifest))
            }
        } else {
            id = sourceId
            manifest = deepCopyMscsJson(sourceManifest)
        }
        val stored = MscsPackage(manifest, pack.assets)
        val archiveTarget = archiveFile(id)
        val metaTarget = metaFile(id)
        rootDir.mkdirs()
        val archiveTemp = tempFileFor(archiveTarget)
        val metaTemp = tempFileFor(metaTarget)
        try {
            writeArchiveAtomically(archiveTemp, stored)
            // 换掉旧包之前先完整读回一遍；存得进却读不出的包不能落地。
            runCatching { FileInputStream(archiveTemp).buffered().use(MscsArchive::read) }.onFailure {
                if (it is MscsContentException) throw it
                throw IllegalStateException("保存后的播放器无法读回：${it.message}", it)
            }
            writeManifestFile(metaTemp, stored.manifest)
            replaceFile(archiveTemp, archiveTarget)
            replaceFile(metaTemp, metaTarget)
        } finally {
            archiveTemp.delete()
            metaTemp.delete()
        }
        bumpRevision()
        id
    }

    /** 删除方案归档与清单元信息；不存在时静默忽略，删除成功会通知 [revision]。 */
    fun delete(id: String) {
        synchronized(storeLock) {
            val safeId = requireSafeId(id)
            val archive = archiveFile(safeId)
            val meta = metaFile(safeId)
            val existed = archive.exists() || meta.exists()
            if (meta.exists()) check(meta.delete()) { "方案元信息删除失败：$safeId" }
            if (archive.exists()) check(archive.delete()) { "方案归档删除失败：$safeId" }
            rootDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith("$safeId.") && it.name.endsWith(MSCS_TEMP_SUFFIX) }
                .forEach { it.delete() }
            if (existed) bumpRevision()
        }
    }

    /**
     * 下载并解析方案包，返回内存对象但不自动落盘，由调用方决定覆盖或另存副本。
     *
     * [url] 是已按下载线路处理过的最终地址。下载跟随调用方协程取消，
     * 超过 [MSCS_MAX_ARCHIVE_BYTES] 时提前截断，避免占用磁盘或内存。
     * 给了 [expectedSha256] 时先核对文件哈希，不一致直接拒绝（主题市场用来确认拿到的是索引里那一版）。
     */
    suspend fun download(url: String, expectedSha256: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> }): MscsPackage = withContext(Dispatchers.IO) {
        val appContext = checkNotNull(context) { "缺少应用上下文，无法下载方案" }
        val (file, _) = downloadCustomFontToTemp(appContext, url) { downloaded, totalBytes ->
            if (downloaded > MSCS_MAX_ARCHIVE_BYTES || totalBytes > MSCS_MAX_ARCHIVE_BYTES) {
                throw IOException("方案包超过 ${formatFontFileSize(MSCS_MAX_ARCHIVE_BYTES)} 上限")
            }
            onProgress(downloaded, totalBytes)
        }
        try {
            if (file.length() > MSCS_MAX_ARCHIVE_BYTES) {
                error("方案包超过 ${formatFontFileSize(MSCS_MAX_ARCHIVE_BYTES)} 上限")
            }
            if (expectedSha256 != null && !sha256Of(file).equals(expectedSha256, ignoreCase = true)) {
                error("下载的主题包与市场记录不一致，请稍后重试")
            }
            val pack = try {
                // 下载的也可能是预设，交给调用方分流。
                FileInputStream(file).buffered().use { input -> MscsArchive.readAny(input) }
            } catch (error: Exception) {
                throw IllegalStateException("下载的方案包无法解析：${error.message ?: "格式错误"}", error)
            }
            // 归档解析已校验清单与资源路径，这里再核对一次 id 与资源路径，防止异常实现绕过约束。
            require(isSafeMscsId((pack.manifest.opt("id") as? String).orEmpty())) { "方案清单中的 id 不合法" }
            requireSafeAssets(pack.assets)
            pack
        } finally {
            file.delete()
        }
    }

    private fun requireSafeId(id: String): String {
        require(isSafeMscsId(id)) { "方案 id 只能包含安全字符：${id.take(64)}" }
        return id
    }

    /**
     * 列表阶段不解析资源，只轻量核对归档头尾是否为完整 ZIP，提前隔离明显损坏的文件。
     * 归档层写入的样式包统一为 ZIP，因此这里只需检查头标记与结束记录。
     */
    private fun looksLikeCompleteArchive(file: File): Boolean {
        if (!file.isFile) return false
        val length = file.length()
        if (length < 22L) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(2)
                raf.readFully(head)
                if (head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) return@use false
                val tailSize = minOf(length, 22L + 0xFFFFL).toInt()
                val tail = ByteArray(tailSize)
                raf.seek(length - tailSize)
                raf.readFully(tail)
                for (offset in tail.size - 22 downTo 0) {
                    if (tail[offset].toInt() == 0x50 && tail[offset + 1].toInt() == 0x4B &&
                        tail[offset + 2].toInt() == 0x05 && tail[offset + 3].toInt() == 0x06
                    ) {
                        val commentLength = (tail[offset + 20].toInt() and 0xFF) or
                            ((tail[offset + 21].toInt() and 0xFF) shl 8)
                        if (offset + 22 + commentLength == tail.size) return@use true
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    private fun requireSafeAssets(assets: Map<String, ByteArray>) {
        assets.keys.forEach { path ->
            require(isSafeMscsAssetPath(path)) { "方案资源路径不允许路径逃逸：$path" }
        }
    }

    private fun copyDisplayName(sourceManifest: JSONObject): String {
        val sourceName = (sourceManifest.opt("name") as? String).orEmpty().trim()
        val base = sourceName.ifBlank {
            (sourceManifest.opt("id") as? String).orEmpty().ifBlank { "未命名方案" }
        }
        return "$base 副本"
    }

    /** 生成不会与现有方案冲突的副本 id，字符集满足清单安全规则。 */
    private fun generateCopyId(): String {
        while (true) {
            val candidate = UUID.randomUUID().toString().replace("-", "").take(12)
            if (!archiveFile(candidate).exists() && !metaFile(candidate).exists()) return candidate
        }
    }

    private fun archiveFile(id: String): File = File(rootDir, id + MSCS_ARCHIVE_SUFFIX)

    private fun metaFile(id: String): File = File(rootDir, id + MSCS_MANIFEST_SUFFIX)

    private fun tempFileFor(target: File): File =
        File(target.parentFile, "${target.name}.${UUID.randomUUID().toString().take(8)}$MSCS_TEMP_SUFFIX")

    /** 归档写入到临时文件并同步到磁盘；写入方即使关闭输出流也不会提前关掉底层文件。 */
    private fun writeArchiveAtomically(target: File, pack: MscsPackage) {
        FileOutputStream(target).use { raw ->
            val output = NonClosingOutputStream(raw)
            MscsArchive.write(pack, output)
            output.flush()
            runCatching { raw.fd.sync() }
        }
    }

    private fun writeManifestFile(target: File, manifest: JSONObject) {
        val bytes = manifest.toString().toByteArray(Charsets.UTF_8)
        FileOutputStream(target).use { output ->
            output.write(bytes)
            output.flush()
            runCatching { output.fd.sync() }
        }
    }

    private fun writeManifestAtomically(target: File, manifest: JSONObject) {
        val temp = tempFileFor(target)
        try {
            writeManifestFile(temp, manifest)
            replaceFile(temp, target)
        } finally {
            temp.delete()
        }
    }

    /** 优先原子改名；Windows 测试环境不能直接覆盖已存在文件时先删旧文件再改名。 */
    private fun replaceFile(temporary: File, target: File) {
        if (temporary.renameTo(target)) return
        if (target.exists()) target.delete()
        check(temporary.renameTo(target)) { "无法写入方案文件：${target.name}" }
    }

    private fun syncManifestSidecar(id: String, manifest: JSONObject) {
        val meta = metaFile(id)
        val current = if (meta.isFile && meta.length() <= MSCS_MAX_MANIFEST_BYTES) {
            runCatching { JSONObject(meta.readText()) }.getOrNull()
        } else {
            null
        }
        if (current != null && current.toString() == manifest.toString()) return
        runCatching {
            rootDir.mkdirs()
            writeManifestAtomically(meta, manifest)
        }
    }

    /** 把损坏归档及其清单元信息一起移入隔离目录，避免列表和后续加载反复踩到坏包。 */
    private fun isolatePackage(id: String) {
        if (quarantineEntry(archiveFile(id), metaFile(id))) bumpRevision()
    }

    private fun quarantineEntry(first: File, second: File): Boolean {
        val removedFirst = quarantine(first)
        val removedSecond = quarantine(second)
        return removedFirst || removedSecond
    }

    /** 隔离单个坏文件，返回是否确实从正常目录移走或删除。 */
    private fun quarantine(file: File): Boolean {
        if (!file.exists()) return false
        val directory = File(rootDir, MSCS_QUARANTINE_DIR_NAME).apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        var target = File(directory, "${stamp}_${file.name}")
        var counter = 1
        while (target.exists()) {
            target = File(directory, "${stamp}_${counter++}_${file.name}")
        }
        if (file.renameTo(target)) return true
        // 改名失败时复制后删除原文件，保证坏包不再暴露在正常目录。
        runCatching {
            file.copyTo(target, overwrite = true)
            file.delete()
        }.onFailure { file.delete() }
        return !file.exists()
    }

    /** 让写入方可以自行 close 而不真正关闭底层文件流，便于写完后再 fsync。 */
    private class NonClosingOutputStream(raw: OutputStream) : FilterOutputStream(raw) {
        override fun close() {
            flush()
        }
    }

    companion object {
        private val storeLock = Any()
        private val mutableRevision = MutableStateFlow(0)

        /** 保存或删除方案后递增，供界面观察并重新读取列表。 */
        val revision: StateFlow<Int> = mutableRevision.asStateFlow()

        private fun bumpRevision() {
            mutableRevision.value = mutableRevision.value + 1
        }
    }
}

/** 解析 GitHub Release 接口返回的 JSON，按 .mscs 优先、.zip 次之挑选方案包附件。 */
internal fun parseMscsReleaseAssets(jsonText: String): List<CustomFontRemoteAsset> {
    val trimmed = jsonText.trim()
    if (trimmed.isEmpty()) return emptyList()
    val releases = ArrayList<JSONObject>()
    runCatching {
        if (trimmed.startsWith("[")) {
            val array = JSONArray(trimmed)
            for (index in 0 until array.length()) {
                val release = array.optJSONObject(index) ?: continue
                if (!release.optBoolean("draft", false)) releases += release
            }
        } else {
            releases += JSONObject(trimmed)
        }
    }.getOrElse { return emptyList() }

    val seenUrls = HashSet<String>()
    val result = ArrayList<CustomFontRemoteAsset>()
    for (release in releases) {
        val assets = release.optJSONArray("assets") ?: continue
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name").trim()
            val url = asset.optString("browser_download_url").trim()
            val size = asset.optLong("size", 0L).coerceAtLeast(0L)
            if (name.isEmpty() || url.isEmpty() || !isMscsPackageFileName(name)) continue
            if (seenUrls.add(url)) result += CustomFontRemoteAsset(name, url, size)
        }
        if (result.isNotEmpty()) break
    }
    val mscsAssets = result.filter { it.name.lowercase(Locale.ROOT).endsWith(".mscs") }
    val zipAssets = result.filter { it.name.lowercase(Locale.ROOT).endsWith(".zip") }
    return mscsAssets + zipAssets
}

private fun isMscsPackageFileName(name: String): Boolean {
    val lower = name.trim().lowercase(Locale.ROOT)
    return lower.endsWith(".mscs") || lower.endsWith(".zip")
}

/** 有 .mscs 时只提供 .mscs，避免源码包等无关压缩包混入选择；超过大小上限的附件直接排除。 */
internal fun selectableMscsAssets(assets: List<CustomFontRemoteAsset>): List<CustomFontRemoteAsset> {
    val packages = assets.filter { it.name.endsWith(".mscs", ignoreCase = true) }.ifEmpty { assets }
    return packages.filter { it.sizeBytes <= MSCS_MAX_ARCHIVE_BYTES }
}

// 字体链路的 Release 附件解析只认字体与 .zip，这里沿用同一组 API 地址与请求头，改按 .mscs 优先挑选方案包。
internal fun fetchMscsReleaseAssets(target: CustomFontLinkTarget.GitHubRelease): List<CustomFontRemoteAsset> {
    val apiUrls = if (target.tag != null) {
        listOf("https://api.github.com/repos/${target.owner}/${target.repo}/releases/tags/${target.tag}")
    } else {
        listOf(
            "https://api.github.com/repos/${target.owner}/${target.repo}/releases/latest",
            "https://api.github.com/repos/${target.owner}/${target.repo}/releases?per_page=5",
        )
    }
    var lastError: String? = null
    for (apiUrl in apiUrls) {
        val response = runCatching {
            PlatformHttp.get(
                apiUrl,
                headers = mapOf("Accept" to "application/vnd.github+json", "User-Agent" to "MusicOne-Android"),
            )
        }.getOrElse { error ->
            val apiCode = (error as? PlatformApiException)?.apiCode
            lastError = when {
                apiCode == 403 -> "GitHub API 访问受限（HTTP 403），建议直接粘贴方案包下载链接"
                apiCode != null -> "未找到对应 Release（HTTP $apiCode）"
                else -> "无法连接 GitHub API：${error.message ?: error.javaClass.simpleName}（可直接粘贴方案包或 Release 下载链接）"
            }
            continue
        }
        if (response.status == 200) {
            val assets = parseMscsReleaseAssets(response.text)
            if (assets.isNotEmpty()) return assets
            lastError = "该 Release 下未找到 .mscs 或 .zip 方案包附件"
        } else if (response.status == 403) {
            lastError = "GitHub API 访问受限（HTTP 403），建议直接粘贴方案包下载链接"
        } else {
            lastError = "未找到对应 Release（HTTP ${response.status}）"
        }
    }
    throw IllegalStateException(lastError ?: "未找到可下载的方案包")
}

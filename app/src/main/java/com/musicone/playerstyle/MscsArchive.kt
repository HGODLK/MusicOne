package com.musicone.playerstyle

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** 解析后的纯数据样式包，只包含 manifest 与资源字节，不依赖 Android 上下文。 */
internal data class MscsPackage(
    val manifest: JSONObject,
    val assets: Map<String, ByteArray>,
)

/** 输入归档（含 ZIP 结构）大小上限。 */
internal const val MSCS_MAX_ARCHIVE_BYTES = 136L * 1024L * 1024L

/** 解压后 manifest 与全部资源的总大小上限。 */
internal const val MSCS_MAX_TOTAL_BYTES = 128L * 1024L * 1024L

/** manifest.json 或裸 JSON 的大小上限。 */
internal const val MSCS_MAX_MANIFEST_BYTES = 1L * 1024L * 1024L

/** 单个资源文件的大小上限，与清单层的图片上限保持一致。 */
internal const val MSCS_MAX_ASSET_BYTES = 4L * 1024L * 1024L

/** 资源文件数量上限，不包含 manifest.json。 */
internal const val MSCS_MAX_ASSET_COUNT = 256

/** ZIP 条目数量上限，包含 manifest.json 与目录条目。 */
internal const val MSCS_MAX_ENTRY_COUNT = 512

/** 单个资源相对路径的长度上限，与清单校验保持同一口径。 */
internal const val MSCS_MAX_PATH_LENGTH = 200

internal const val MSCS_MANIFEST_NAME = "manifest.json"

private val MSCS_SAFE_PATH_SEGMENT = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

/**
 * 样式包的唯一数据入口：支持 ZIP 与裸 JSON 导入，导出统一写入 ZIP。
 * 该方法组不持有文件或平台状态，调用方负责流的生命周期。
 */
internal object MscsArchive {
    fun read(input: InputStream): MscsPackage {
        val bytes = readInputBounded(input)
        require(bytes.isNotEmpty()) { "样式包为空" }
        val pack = if (isZipHeader(bytes)) readZip(bytes) else readRawJson(bytes)
        try { validateMscs(pack) }
        catch (error: IllegalArgumentException) { throw MscsContentException(error.message ?: "内容校验失败", error) }
        return pack
    }

    /** 预设包与播放器包共用归档格式，按清单的 format 分别校验。 */
    fun readAny(input: InputStream): MscsPackage {
        val bytes = readInputBounded(input)
        require(bytes.isNotEmpty()) { "样式包为空" }
        val pack = if (isZipHeader(bytes)) readZip(bytes) else readRawJson(bytes)
        try { if (isMscsPreset(pack.manifest)) validateMscsPreset(pack) else validateMscs(pack) }
        catch (error: IllegalArgumentException) { throw MscsContentException(error.message ?: "内容校验失败", error) }
        return pack
    }

    fun write(pack: MscsPackage, output: OutputStream) {
        val manifestBytes = encodeManifest(pack.manifest)
        validateAssetsForWrite(pack.assets, manifestBytes.size.toLong())
        writeZip(manifestBytes, pack.assets, output)
    }
}

private fun readInputBounded(input: InputStream): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        require(total <= MSCS_MAX_ARCHIVE_BYTES) {
            "样式包超过 ${MSCS_MAX_ARCHIVE_BYTES / (1024L * 1024L)} MB 上限"
        }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

private fun isZipHeader(bytes: ByteArray): Boolean =
    bytes.size >= 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()

private fun readRawJson(bytes: ByteArray): MscsPackage {
    require(bytes.size.toLong() <= MSCS_MAX_MANIFEST_BYTES) {
        "裸 JSON 超过 ${MSCS_MAX_MANIFEST_BYTES / (1024L * 1024L)} MB 上限"
    }
    return MscsPackage(parseMscsManifest(bytes), emptyMap())
}

private fun readZip(bytes: ByteArray): MscsPackage {
    val central = readZipCentralDirectory(bytes)
    require(central.size <= MSCS_MAX_ENTRY_COUNT) { "ZIP 条目数量超过 $MSCS_MAX_ENTRY_COUNT 上限" }

    val assets = LinkedHashMap<String, ByteArray>()
    val seenNames = HashSet<String>(central.size)
    val seenFolded = HashSet<String>(central.size)
    var manifestBytes: ByteArray? = null
    var totalBytes = 0L
    var entryCount = 0

    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                require(entryCount <= MSCS_MAX_ENTRY_COUNT) { "ZIP 条目数量超过 $MSCS_MAX_ENTRY_COUNT 上限" }

                val name = entry.name
                require(seenNames.add(name) && seenFolded.add(name.lowercase(Locale.ROOT))) {
                    "样式包存在重复条目：$name"
                }
                requireValidZipEntryPath(name, entry.isDirectory)
                val meta = central[name]
                    ?: throw IllegalArgumentException("ZIP 条目与中央目录不一致：$name")
                require(meta.directory == entry.isDirectory) { "ZIP 条目类型不一致：$name" }

                if (entry.isDirectory) {
                    // 目录条目同样按上限读取，避免借目录名夹带数据绕过大小限制。
                    require(meta.size == 0L) { "ZIP 目录条目不能携带数据：$name" }
                    readZipEntry(zip, entry, meta, 0L)
                    zip.closeEntry()
                    continue
                }

                val maxBytes = if (name == MSCS_MANIFEST_NAME) {
                    MSCS_MAX_MANIFEST_BYTES
                } else {
                    requireValidMscsAssetPath(name)
                    require(assets.size < MSCS_MAX_ASSET_COUNT) { "资源数量超过 $MSCS_MAX_ASSET_COUNT 上限" }
                    mscsAssetByteLimit(name)
                }
                if (name == MSCS_MANIFEST_NAME) {
                    require(manifestBytes == null) { "样式包包含重复的 manifest.json" }
                }

                val remaining = MSCS_MAX_TOTAL_BYTES - totalBytes
                require(meta.size <= maxBytes) {
                    "ZIP 条目超过大小上限：$name"
                }
                require(meta.size <= remaining) {
                    "样式包解压后总大小超过 ${MSCS_MAX_TOTAL_BYTES / (1024L * 1024L)} MB 上限"
                }
                val data = readZipEntry(zip, entry, meta, minOf(maxBytes, remaining))
                totalBytes += data.size.toLong()
                if (name == MSCS_MANIFEST_NAME) {
                    manifestBytes = data
                } else {
                    assets[name] = data
                }
                zip.closeEntry()
            }
        }
    } catch (error: IOException) {
        throw IllegalArgumentException("ZIP 数据已损坏", error)
    }

    require(entryCount == central.size && seenNames == central.keys) {
        "ZIP 条目数量与中央目录不一致"
    }
    val actualManifest = manifestBytes ?: throw IllegalArgumentException("样式包缺少 manifest.json")
    return MscsPackage(parseMscsManifest(actualManifest), assets)
}

private fun readZipEntry(
    zip: ZipInputStream,
    entry: ZipEntry,
    meta: ZipCentralEntry,
    maxBytes: Long,
): ByteArray {
    require(meta.size <= maxBytes) { "ZIP 条目超过大小上限：${entry.name}" }
    require(entry.method == meta.method) { "ZIP 条目压缩方式不一致：${entry.name}" }

    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    val crc = java.util.zip.CRC32()
    var total = 0L
    while (true) {
        val count = zip.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        require(total <= maxBytes) { "ZIP 条目超过大小上限：${entry.name}" }
        out.write(buffer, 0, count)
        crc.update(buffer, 0, count)
    }
    require(total == meta.size) { "ZIP 条目大小不一致：${entry.name}" }
    require(crc.value == meta.crc) { "ZIP 条目校验和不匹配：${entry.name}" }
    return out.toByteArray()
}

private fun requireValidZipEntryPath(name: String, directory: Boolean) {
    require(name.isNotEmpty() && name.length <= MSCS_MAX_PATH_LENGTH + 1) { "ZIP 条目路径长度无效" }
    require(!name.startsWith("/") && !name.contains('\\')) { "ZIP 条目必须使用相对路径：$name" }
    require(name.none { it < ' ' || it == '\u007F' }) { "ZIP 条目路径包含非法控制字符" }

    if (directory) {
        require(name.endsWith("/")) { "ZIP 目录条目路径无效：$name" }
        val path = name.dropLast(1)
        validateMscsRelativePath(path)
        require(path != MSCS_MANIFEST_NAME) { "ZIP 目录条目不能命名为 manifest.json" }
    } else if (name != MSCS_MANIFEST_NAME) {
        requireValidMscsAssetPath(name)
    }
}

internal fun requireValidMscsAssetPath(path: String) {
    validateMscsRelativePath(path)
    require(path != MSCS_MANIFEST_NAME) { "assets 不能包含 manifest.json" }
    require(!path.contains("://")) { "资源路径不能包含协议前缀：$path" }
}

private fun validateMscsRelativePath(path: String) {
    require(path.isNotEmpty() && path.length <= MSCS_MAX_PATH_LENGTH) { "资源路径长度无效" }
    require(!path.startsWith("/") && !path.contains('\\')) { "资源路径必须使用相对路径：$path" }
    require(path.none { it < ' ' || it == '\u007F' }) { "资源路径包含非法控制字符" }
    val segments = path.split('/')
    require(segments.all { MSCS_SAFE_PATH_SEGMENT.matches(it) }) {
        "资源路径包含非法片段：$path"
    }
}

private fun parseMscsManifest(bytes: ByteArray): JSONObject {
    require(bytes.size.toLong() <= MSCS_MAX_MANIFEST_BYTES) {
        "manifest 超过 ${MSCS_MAX_MANIFEST_BYTES / (1024L * 1024L)} MB 上限"
    }
    return parseMscsJsonObject(bytes)
}

private fun encodeManifest(manifest: JSONObject): ByteArray {
    val text = try {
        manifest.toString()
    } catch (error: Exception) {
        throw IllegalArgumentException("manifest 无法序列化为 JSON", error)
    }
    val bytes = text.toByteArray(Charsets.UTF_8)
    require(bytes.size.toLong() <= MSCS_MAX_MANIFEST_BYTES) {
        "manifest 超过 ${MSCS_MAX_MANIFEST_BYTES / (1024L * 1024L)} MB 上限"
    }
    // 写出前再走一次严格语法校验，避免产生 org.json 宽松语法或其他非标准 JSON。
    validateStrictJsonObject(decodeMscsUtf8(bytes, 0, bytes.size, MSCS_MANIFEST_NAME))
    return bytes
}

private fun validateAssetsForWrite(assets: Map<String, ByteArray>, manifestSize: Long) {
    require(assets.size <= MSCS_MAX_ASSET_COUNT) { "资源数量超过 $MSCS_MAX_ASSET_COUNT 上限" }
    var totalBytes = manifestSize
    val folded = HashSet<String>(assets.size)
    for ((path, data) in assets) {
        require(path != MSCS_MANIFEST_NAME) { "assets 不能包含 manifest.json" }
        requireValidMscsAssetPath(path)
        require(folded.add(path.lowercase(Locale.ROOT))) { "资源路径重复：$path" }
        require(data.size.toLong() <= mscsAssetByteLimit(path)) { "资源文件超过大小上限：$path" }
        totalBytes += data.size.toLong()
        require(totalBytes <= MSCS_MAX_TOTAL_BYTES) {
            "样式包解压后总大小超过 ${MSCS_MAX_TOTAL_BYTES / (1024L * 1024L)} MB 上限"
        }
    }
}
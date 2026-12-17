package com.musicone.playerstyle

import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 中央目录中的单个 ZIP 条目摘要，用于与流式读取结果交叉校验。 */
internal data class ZipCentralEntry(
    val directory: Boolean,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
)

private const val ZIP_EOCD_SIGNATURE = 0x06054b50L
private const val ZIP_CENTRAL_SIGNATURE = 0x02014b50L
private const val ZIP_EOCD_MIN_SIZE = 22
private const val ZIP_MAX_COMMENT_SIZE = 0xFFFF

/**
 * 解析并校验 ZIP 中央目录。流式解压本身不会校验中央目录，
 * 因此这里补充结束记录、目录范围、条目数量、加密与压缩方式检查。
 */
internal fun readZipCentralDirectory(bytes: ByteArray): Map<String, ZipCentralEntry> {
    val eocdOffset = findZipEndOfCentralDirectory(bytes)
    val diskNumber = littleEndian16(bytes, eocdOffset + 4)
    val centralDiskNumber = littleEndian16(bytes, eocdOffset + 6)
    val diskEntryCount = littleEndian16(bytes, eocdOffset + 8)
    val totalEntryCount = littleEndian16(bytes, eocdOffset + 10)
    val centralSize = littleEndian32(bytes, eocdOffset + 12)
    val centralOffset = littleEndian32(bytes, eocdOffset + 16)

    require(diskNumber == 0 && centralDiskNumber == 0) { "不支持分卷 ZIP 样式包" }
    require(diskEntryCount == totalEntryCount) { "ZIP 分卷条目数量异常" }
    require(totalEntryCount != 0xFFFF) { "不支持 ZIP64 样式包" }
    require(totalEntryCount <= MSCS_MAX_ENTRY_COUNT) { "ZIP 条目数量超过 $MSCS_MAX_ENTRY_COUNT 上限" }
    require(centralSize != 0xFFFFFFFFL && centralOffset != 0xFFFFFFFFL) { "不支持 ZIP64 样式包" }
    require(centralOffset + centralSize == eocdOffset.toLong()) { "ZIP 中央目录范围异常" }

    val entries = LinkedHashMap<String, ZipCentralEntry>(totalEntryCount)
    val foldedNames = HashSet<String>(totalEntryCount)
    var position = centralOffset.toInt()
    val end = (centralOffset + centralSize).toInt()
    repeat(totalEntryCount) {
        require(position <= end - 46) { "ZIP 中央目录条目不完整" }
        require(littleEndian32(bytes, position) == ZIP_CENTRAL_SIGNATURE) {
            "ZIP 中央目录签名无效"
        }
        val flags = littleEndian16(bytes, position + 8)
        val method = littleEndian16(bytes, position + 10)
        val crc = littleEndian32(bytes, position + 16)
        val compressedSize = littleEndian32(bytes, position + 20)
        val size = littleEndian32(bytes, position + 24)
        val nameLength = littleEndian16(bytes, position + 28)
        val extraLength = littleEndian16(bytes, position + 30)
        val commentLength = littleEndian16(bytes, position + 32)
        require(nameLength > 0) { "ZIP 条目名称为空" }
        require((flags and 0x0001) == 0) { "不支持加密 ZIP 条目" }
        require(method == ZipEntry.STORED || method == ZipEntry.DEFLATED) { "不支持的 ZIP 压缩方式：$method" }

        val nameStart = position + 46
        val next = nameStart + nameLength + extraLength + commentLength
        require(next <= end) { "ZIP 中央目录条目越界" }
        val name = decodeMscsUtf8(bytes, nameStart, nameLength, "ZIP 条目名称")
        require(compressedSize <= bytes.size.toLong()) { "ZIP 条目压缩大小异常：$name" }
        val entry = ZipCentralEntry(
            directory = name.endsWith("/"),
            method = method,
            crc = crc,
            compressedSize = compressedSize,
            size = size,
        )
        require(entries.put(name, entry) == null) { "ZIP 存在重复条目：$name" }
        require(foldedNames.add(name.lowercase(Locale.ROOT))) { "ZIP 存在仅大小写不同的重复条目：$name" }
        position = next
    }
    require(position == end) { "ZIP 中央目录长度异常" }
    return entries
}

/** 将 manifest 与全部资源写入 ZIP；manifest 固定为首个条目，资源保持传入顺序。 */
internal fun writeZip(manifestBytes: ByteArray, assets: Map<String, ByteArray>, output: OutputStream) {
    // 关闭 ZIP 流以释放 Deflater，但通过包装流保证不关闭调用方传入的 output。
    ZipOutputStream(NonClosingOutputStream(output)).use { zip ->
        zip.putNextEntry(ZipEntry(MSCS_MANIFEST_NAME))
        zip.write(manifestBytes)
        zip.closeEntry()
        for ((name, data) in assets) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(data)
            zip.closeEntry()
        }
    }
}

private class NonClosingOutputStream(private val delegate: OutputStream) : OutputStream() {
    override fun write(byte: Int) = delegate.write(byte)

    override fun write(bytes: ByteArray, offset: Int, length: Int) =
        delegate.write(bytes, offset, length)

    override fun flush() = delegate.flush()

    override fun close() = flush()
}

private fun findZipEndOfCentralDirectory(bytes: ByteArray): Int {
    require(bytes.size >= ZIP_EOCD_MIN_SIZE) { "ZIP 文件过短或已损坏" }
    val earliest = maxOf(0, bytes.size - ZIP_EOCD_MIN_SIZE - ZIP_MAX_COMMENT_SIZE)
    for (offset in bytes.size - ZIP_EOCD_MIN_SIZE downTo earliest) {
        if (littleEndian32(bytes, offset) != ZIP_EOCD_SIGNATURE) continue
        val commentLength = littleEndian16(bytes, offset + 20)
        if (offset + ZIP_EOCD_MIN_SIZE + commentLength == bytes.size) return offset
    }
    throw IllegalArgumentException("ZIP 文件结束记录缺失或已损坏")
}

private fun littleEndian16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun littleEndian32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
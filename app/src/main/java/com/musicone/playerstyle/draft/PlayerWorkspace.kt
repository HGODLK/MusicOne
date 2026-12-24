package com.musicone.playerstyle.draft

import android.content.Context
import com.musicone.playerstyle.MSCS_MAX_ASSET_COUNT
import com.musicone.playerstyle.MSCS_MAX_MANIFEST_BYTES
import com.musicone.playerstyle.MSCS_MAX_TOTAL_BYTES
import com.musicone.playerstyle.MscsPackage
import com.musicone.playerstyle.isSafeMscsAssetPath
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

/** 工作区已满，清掉能清的也放不下。 */
internal class PlayerWorkspaceFullException(message: String) : IOException(message)

/**
 * Mio 做播放器用的工作区：草稿、素材、用户上传图片和快照都在一个私有目录里，合计不超过 [limit]。
 * 每次修改立即写盘；素材按内容哈希存，多份草稿用同一张图只占一份。方法都会读写磁盘，不要在主线程调用。
 */
internal class PlayerWorkspace(private val root: File, private val limit: Long = LIMIT_BYTES,
    private val now: () -> Long = System::currentTimeMillis) {
    private var protectedSnapshotsProvider: () -> Set<String> = { emptySet() }
    private val drafts = File(root, "drafts")
    private val blobs = File(root, "blobs")
    private val snapshots = File(root, "snapshots")
    private val uploads = File(root, "uploads")

    init { for (directory in listOf(drafts, blobs, snapshots, uploads)) directory.listFiles { file -> file.name.endsWith(TEMPORARY) }?.forEach(File::delete) }

    /** 注册仍在上下文中的截图编号提供方，避免腾空间时把还在上下文里的截图删掉。 */
    @Synchronized fun setProtectedSnapshotsProvider(provider: () -> Set<String>) {
        protectedSnapshotsProvider = provider
    }

    @Synchronized fun list(): List<PlayerDraft> = files(drafts).mapNotNull { file ->
        runCatching { PlayerDraft.of(JSONObject(file.readText())) }.getOrNull() }.sortedByDescending { it.updatedAt }

    @Synchronized fun load(id: String): PlayerDraft? = draftFile(id)?.takeIf(File::isFile)?.let { PlayerDraft.of(JSONObject(it.readText())) }

    @Synchronized fun create(manifest: JSONObject, assets: Map<String, ByteArray>, origin: String?, conversation: String?): PlayerDraft {
        require(assets.size <= MSCS_MAX_ASSET_COUNT) { "素材最多 $MSCS_MAX_ASSET_COUNT 个" }
        require(assets.values.sumOf { it.size.toLong() } <= MSCS_MAX_TOTAL_BYTES) { "素材合计不能超过 ${MSCS_MAX_TOTAL_BYTES shr 20}MB" }
        val hashes = assets.mapValues { (_, bytes) -> sha256(bytes) }
        val keep = hashes.values.toSet()
        for ((path, bytes) in assets) {
            val target = File(blobs, hashes.getValue(path))
            if (!target.isFile) write(target, bytes, keep)
        }
        val time = now()
        val draft = PlayerDraft(UUID.randomUUID().toString().take(8), manifest.optString("name"), origin, conversation, time, time, 1, manifest, hashes)
        save(draft)
        return draft
    }

    /** 把一份图片素材按内容哈希写入草稿的独立 blob 池，与原对话生命周期解耦。 */
    @Synchronized fun putAsset(draft: PlayerDraft, path: String, bytes: ByteArray): Map<String, String> {
        require(isSafeMscsAssetPath(path) && !path.startsWith("layouts/")) { "素材路径不合法：$path（请放到 assets/ 下，不能写 layouts/）" }
        val hash = sha256(bytes)
        val next = draft.assets + (path to hash)
        require(next.size <= MSCS_MAX_ASSET_COUNT) { "素材最多 $MSCS_MAX_ASSET_COUNT 个" }
        val total = next.values.distinct().sumOf { key ->
            if (key == hash) bytes.size.toLong() else File(blobs, key).takeIf(File::isFile)?.length() ?: 0L
        }
        require(total <= MSCS_MAX_TOTAL_BYTES) { "素材合计不能超过 ${MSCS_MAX_TOTAL_BYTES shr 20}MB" }
        val target = File(blobs, hash)
        if (!target.isFile) write(target, bytes, next.values.toSet())
        return next
    }

    /** 整份写盘；[draft] 由 [PlayerDraft.changed] 得到。 */
    @Synchronized fun save(draft: PlayerDraft) {
        require(draft.manifest.toString().toByteArray().size <= MSCS_MAX_MANIFEST_BYTES) { "清单超过 ${MSCS_MAX_MANIFEST_BYTES shr 20}MB，先精简布局" }
        write(requireNotNull(draftFile(draft.id)), draft.json().toString().toByteArray(), draft.assets.values.toSet())
    }

    @Synchronized fun delete(id: String): Boolean {
        val deleted = draftFile(id)?.delete() == true
        if (deleted) unusedBlobs(emptySet()).forEach(File::delete)
        return deleted
    }

    /** 读成能检查、能渲染的包；清单是副本。 */
    /** 打包给检查、试用、导入和导出使用；旧草稿没有作者时在这里补上。 */
    @Synchronized fun pack(draft: PlayerDraft): MscsPackage = MscsPackage(withDraftAuthor(JSONObject(draft.manifest.toString())),
        draft.assets.mapNotNull { (path, hash) -> File(blobs, hash).takeIf(File::isFile)?.let { path to it.readBytes() } }.toMap())

    @Synchronized fun addSnapshot(image: ByteArray): String {
        val id = "${now()}-${UUID.randomUUID().toString().take(6)}"
        write(File(snapshots, "$id.jpg"), image, emptySet())
        return id
    }

    /** 保存用户发送的图片，计入工作区总上限，不会被自动淘汰，只在删除对话或发送前取消时清理。 */
    @Synchronized fun addUpload(image: ByteArray): String {
        val id = "u-${now()}-${UUID.randomUUID().toString().take(6)}"
        write(File(uploads, "$id.jpg"), image, emptySet())
        return id
    }

    /** 原件流式写入，缩略图单独保存；编号携带格式、尺寸与字节数，不泄露本地路径。 */
    @Synchronized fun addMedia(source: File, format: String, width: Int, height: Int, preview: ByteArray): String {
        require(format.matches(Regex("[a-z0-9]{2,8}")) && width > 0 && height > 0)
        val id = "u-$format-$width-$height-${source.length()}-${UUID.randomUUID().toString().take(12)}"
        require(SAFE_NAME.matches(id))
        val raw = File(uploads, "$id.raw")
        ensureRoom(source.length() + preview.size, raw, emptySet())
        write(File(uploads, "$id.jpg"), preview, emptySet())
        try {
            source.inputStream().use { input -> raw.outputStream().use { input.copyTo(it) } }
            return id
        } catch (error: Throwable) {
            deleteUploads(listOf(id))
            throw error
        }
    }

    @Synchronized fun original(id: String): File? {
        if (!SAFE_NAME.matches(id)) return null
        return File(uploads, "$id.raw").takeIf(File::isFile) ?: imageFile(id)
    }

    /** 快照可能因为腾地方被清掉，此时返回空。 */
    @Synchronized fun snapshot(id: String): ByteArray? =
        if (SAFE_NAME.matches(id)) File(snapshots, "$id.jpg").takeIf(File::isFile)?.readBytes() else null

    /** 按编号读取用户上传图片或播放器截图的本地文件。 */
    @Synchronized fun imageFile(id: String): File? {
        if (!SAFE_NAME.matches(id)) return null
        return File(uploads, "$id.jpg").takeIf(File::isFile) ?: File(snapshots, "$id.jpg").takeIf(File::isFile)
    }

    /** 按编号读取用户上传图片或播放器截图的字节内容。 */
    @Synchronized fun imageBytes(id: String): ByteArray? = imageFile(id)?.readBytes()

    /** 删除指定编号的用户上传图片（用于取消待发图片或删除对话）。 */
    @Synchronized fun deleteUploads(ids: Collection<String>) {
        ids.forEach { id -> if (SAFE_NAME.matches(id)) {
            File(uploads, "$id.jpg").delete()
            File(uploads, "$id.raw").delete()
        } }
    }

    @Synchronized fun usedBytes(): Long = listOf(drafts, blobs, snapshots, uploads).sumOf { files(it).sumOf(File::length) }

    private fun draftFile(id: String) = if (SAFE_NAME.matches(id)) File(drafts, "$id.json") else null

    private fun write(target: File, bytes: ByteArray, keep: Set<String>) {
        ensureRoom(bytes.size - target.length(), target, keep)
        if (!target.parentFile!!.isDirectory && !target.parentFile!!.mkdirs()) throw IOException("无法创建工作区目录")
        val temporary = File(target.parentFile, target.name + TEMPORARY)
        try {
            temporary.outputStream().use { it.write(bytes); it.fd.sync() }
            if (!temporary.renameTo(target)) {
                target.delete()
                if (!temporary.renameTo(target)) throw IOException("写入工作区失败")
            }
        } finally { temporary.delete() }
    }

    /** 先删不在上下文里的最旧快照，再删没有草稿使用的素材；用户图、仍在上下文中的截图和草稿不自动删除。 */
    private fun ensureRoom(added: Long, target: File, keep: Set<String>) {
        var over = usedBytes() + added - limit
        if (over <= 0) return
        val protectedSnapshots = runCatching { protectedSnapshotsProvider() }.getOrDefault(emptySet())
        val removableSnapshots = files(snapshots)
            .filter { file -> file.name.removeSuffix(".jpg") !in protectedSnapshots }
            .sortedBy(File::getName)
        for (file in removableSnapshots + unusedBlobs(keep)) {
            if (over <= 0) return
            if (file == target) continue
            val size = file.length()
            if (file.delete()) over -= size
        }
        if (over > 0) throw PlayerWorkspaceFullException("工作区存储已满（上限 ${limit shr 20}MB），可自动清理的旧快照和闲置素材已清完仍放不下。请删除旧对话或不需要的播放器草稿后重试")
    }

    private fun unusedBlobs(keep: Set<String>): List<File> {
        val used = list().flatMapTo(HashSet(keep)) { it.assets.values }
        return files(blobs).filter { it.name !in used }
    }

    private fun files(directory: File) = directory.listFiles { file -> file.isFile && !file.name.endsWith(TEMPORARY) }?.toList().orEmpty()

    companion object {
        const val LIMIT_BYTES = 1024L * 1024 * 1024
        private const val TEMPORARY = ".tmp"
        private val SAFE_NAME = Regex("[0-9A-Za-z-]{1,64}")
        @Volatile private var shared: PlayerWorkspace? = null

        fun get(context: Context): PlayerWorkspace = shared ?: synchronized(this) {
            shared ?: PlayerWorkspace(File(context.applicationContext.noBackupFilesDir, "player_workspace")).also { shared = it } }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

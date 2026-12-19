package com.musicone.playerstyle

import android.content.Context
import java.io.File
import java.io.IOException
import org.json.JSONObject

/** 预设库：每个预设存成 `{id}.mscs`。方法会读写磁盘，不要在主线程调用。 */
internal class MscsPresetStore(private val root: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, "player_presets"))

    @Synchronized fun list(): List<JSONObject> = files().mapNotNull { file ->
        runCatching { file.inputStream().buffered().use(MscsArchive::readAny).manifest.takeIf(::isMscsPreset) }.getOrNull()
    }.sortedBy { it.optString("name") }

    @Synchronized fun load(id: String): MscsPackage? {
        if (!isSafeMscsId(id)) return null
        val file = File(root, "$id$SUFFIX").takeIf(File::isFile) ?: return null
        return file.inputStream().buffered().use(MscsArchive::readAny).takeIf { isMscsPreset(it.manifest) }
    }

    /** 同 id 直接覆盖，相当于更新预设。 */
    @Synchronized fun save(pack: MscsPackage): String {
        validateMscsPreset(pack)
        val id = pack.manifest.getString("id")
        if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建预设目录")
        val target = File(root, "$id$SUFFIX")
        val temporary = File(root, "$id$SUFFIX.tmp")
        try {
            temporary.outputStream().use { MscsArchive.write(pack, it) }
            if (!temporary.renameTo(target)) {
                target.delete()
                if (!temporary.renameTo(target)) throw IOException("写入预设失败")
            }
        } finally { temporary.delete() }
        return id
    }

    @Synchronized fun delete(id: String): Boolean = isSafeMscsId(id) && File(root, "$id$SUFFIX").delete()

    private fun files() = root.listFiles { file -> file.isFile && file.name.endsWith(SUFFIX) }?.toList().orEmpty()

    private companion object { const val SUFFIX = ".mscs" }
}

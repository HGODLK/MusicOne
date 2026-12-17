package com.musicone.playerstyle

import com.musicone.source.runtime.SourceInstance
import com.musicone.source.runtime.SourcePlayerDeclaration
import java.io.InputStream

/** 音源播放器在用户偏好与设置中的稳定标识，音源更新后保持不变。 */
internal fun sourcePlayerKey(sourceId: String, playerId: String): String = "source:$sourceId:$playerId"

/** 读取并校验音源包内自带的 .mscs；缺失或内容不合规时抛出异常，由调用方只跳过该条目。 */
internal fun loadSourcePlayerPack(open: () -> InputStream): MscsPackage = open().use(MscsArchive::read)

/**
 * 把音源清单 players 转成宿主播放器条目。
 * 单个播放页读取或校验失败只跳过自己并通过 onError 说明原因，其余条目与音源本身照常可用。
 */
internal fun sourcePlayerStyles(
    sourceId: String,
    sourceName: String,
    versionName: String,
    declarations: List<SourcePlayerDeclaration>,
    declarationErrors: List<String> = emptyList(),
    instance: SourceInstance? = null,
    open: (String) -> InputStream,
    onError: (String) -> Unit = {},
): List<PlayerStyle> {
    declarationErrors.forEach(onError)
    val result = ArrayList<PlayerStyle>(declarations.size)
    for (declaration in declarations) {
        try {
            val pack = loadSourcePlayerPack { open(declaration.asset) }
            val playerManifest = pack.manifest
            result += PlayerStyle(
                key = sourcePlayerKey(sourceId, declaration.id),
                name = declaration.name,
                kind = "bundled",
                author = playerManifest.optString("author"),
                version = playerManifest.optString("version").ifBlank { versionName },
                description = playerManifest.optString("description"),
                sourceName = sourceName,
                forms = playerManifest.declaredForms(),
                hasSettings = playerManifest.hasSettings(),
                load = { loadSourcePlayerPack { open(declaration.asset) } },
                instance = instance,
                sourceId = sourceId,
                preferred = declaration.isDefault,
            )
        } catch (error: Exception) {
            onError("${declaration.name}（${declaration.id}）：${error.message ?: "读取失败"}")
        }
    }
    return result
}

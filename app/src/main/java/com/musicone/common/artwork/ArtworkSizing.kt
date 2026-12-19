package com.musicone

import android.content.Context
import com.musicone.source.sdk.SourceArtworkRequest
import com.musicone.source.sdk.SourceArtworkSizing
import com.musicone.source.sdk.SourceEntityRef
import com.musicone.source.sdk.artwork
import com.musicone.sourceintegration.SourcePackageController

/**
 * 通用的按尺寸取图：歌曲、专辑、歌手都走这里。宿主只说要多大，地址由音源换算；
 * 音源没实现 SourceArtworkSizing、或给不出时退回原图。宿主不拼任何平台参数。
 */
internal object ArtworkSizing {
    /** 已知原图地址时按尺寸换算；音源未启用或不支持时原样返回。 */
    suspend fun resolve(context: Context, sourceId: String, kind: String, url: String?, reference: SourceEntityRef?, minSide: Int): String? {
        val entry = runCatching { SourcePackageController.get(context).running(sourceId)?.entry }.getOrNull()
        val sized = (entry as? SourceArtworkSizing)?.let { sizing ->
            runCatchingCancellable { sizing.artwork(SourceArtworkRequest(kind, url, reference, minSide))?.url }.getOrNull()
        }
        return sized?.takeIf(String::isNotBlank) ?: url?.takeIf(String::isNotBlank)
    }

    /** 只有实体引用、没有图片地址时（歌手头像、专辑封面），先向音源查原图，再按尺寸换算。 */
    suspend fun resolveEntity(context: Context, sourceId: String, kind: String, reference: SourceEntityRef, minSide: Int): String? {
        val entry = runCatching { SourcePackageController.get(context).running(sourceId)?.entry }.getOrNull() ?: return null
        val original = entry.entities?.let { entities -> runCatchingCancellable { entities.artwork(reference).url }.getOrNull() }
        return resolve(context, sourceId, kind, original, reference, minSide)
    }
}

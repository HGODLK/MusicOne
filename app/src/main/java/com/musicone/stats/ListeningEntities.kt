package com.musicone.stats

import com.musicone.MusicTrack
import com.musicone.source.sdk.SourceEntityRef
import com.musicone.toStoredEntityReference
import org.json.JSONArray
import org.json.JSONObject

/** 记录里的一位歌手：名称必有，实体引用有就存，音源私有 payload 原样保留。 */
internal data class ListeningArtist(val name: String, val ref: SourceEntityRef? = null)

/** 从播放的歌曲里取歌手：音源给了逐个歌手就用，没给再按分隔符拆歌手文字。 */
internal fun MusicTrack.listeningArtists(): List<ListeningArtist> {
    val listed = artistRefs.filter { it.name.isNotBlank() }.map { ListeningArtist(it.name, it.reference) }
    return listed.ifEmpty { listeningArtists(artists).map { ListeningArtist(it) } }
}

internal fun List<ListeningArtist>.toStoredJson(): String = JSONArray(map { artist ->
    JSONObject().put("name", artist.name).apply { artist.ref?.let { put("ref", it.toStoredEntityReference()) } }
}).toString()

internal fun storedListeningArtists(raw: String?, fallback: String): List<ListeningArtist> {
    val parsed = raw?.let { text -> runCatching {
        val array = JSONArray(text)
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            ListeningArtist(item.getString("name"), item.optJSONObject("ref")?.let { runCatching { it.toStoredEntityReference() }.getOrNull() })
        }
    }.getOrNull() }
    // 旧记录没有逐个歌手，退回拆歌手文字。
    return parsed?.takeIf { it.isNotEmpty() } ?: listeningArtists(fallback).map { ListeningArtist(it) }
}

internal fun SourceEntityRef.toStoredText(): String = toStoredEntityReference().toString()
internal fun storedEntityRef(raw: String?): SourceEntityRef? =
    raw?.takeIf(String::isNotBlank)?.let { runCatching { JSONObject(it).toStoredEntityReference() }.getOrNull() }

/**
 * 歌手身份：默认按归一化的名字合并（跨音源同名同一人）；
 * 同一个音源里同名却有不同 id 时，说明是同名的不同歌手，再按“音源:id”分开。
 */
internal class ListeningArtistIdentity(rows: List<ListeningRow>) {
    private val split: Set<String> = rows.flatMap { row -> row.artistList.mapNotNull { artist ->
        val id = artist.ref?.id?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        Triple(listeningNormalize(artist.name), row.source, id)
    } }.distinct().groupBy { it.first to it.second }.filterValues { it.size > 1 }.keys.map { it.first }.toSet()

    fun key(source: String, artist: ListeningArtist): String {
        val name = listeningNormalize(artist.name)
        val id = artist.ref?.id?.takeIf(String::isNotBlank)
        return if (name in split && id != null) "$name#$source:$id" else name
    }
}

/**
 * 专辑身份：专辑名＋主歌手。同一音源里同名专辑有不同 id（不同版本）时按 id 分开；没有专辑名的不参与专辑统计。
 */
internal class ListeningAlbumIdentity(rows: List<ListeningRow>) {
    private fun base(row: ListeningRow) = listeningNormalize(row.album) + "\u0001" +
        listeningNormalize(row.artistList.firstOrNull()?.name.orEmpty())
    private val split: Set<String> = rows.filter { it.albumId.isNotBlank() && listeningNormalize(it.album).isNotEmpty() }
        .map { Triple(base(it), it.source, it.albumId) }.distinct()
        .groupBy { it.first to it.second }.filterValues { it.size > 1 }.keys.map { it.first }.toSet()

    fun key(row: ListeningRow): String? {
        if (listeningNormalize(row.album).isEmpty()) return null
        val base = base(row)
        return if (base in split && row.albumId.isNotBlank()) "$base#${row.source}:${row.albumId}" else base
    }
}

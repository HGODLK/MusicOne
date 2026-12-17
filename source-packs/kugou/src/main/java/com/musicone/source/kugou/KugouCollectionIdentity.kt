package com.musicone.source.kugou

import com.musicone.source.sdk.SourceCollection
import org.json.JSONObject

internal fun kugouCollectionFavoriteKeys(collection: SourceCollection): Set<String> =
    kugouCollectionFavoriteKeys(collection.stableId, runCatching { JSONObject(collection.payload.encoded) }.getOrNull(),
        collection.identity.remoteId)

internal fun kugouCollectionFavoriteKeys(stableId: String, data: JSONObject?, remoteId: String? = null): Set<String> = buildSet {
    add(stableId)
    kugouAlbumId(stableId, remoteId, data)?.let { add("album:$it") }
    if (data == null) return@buildSet
    listOf("global_collection_id", "list_create_gid").forEach { field ->
        data.optString(field).takeIf { it.isNotBlank() && it != "0" && it != "null" }?.let { add("global:$it") }
    }
    val owner = data.optString("list_create_userid")
    val list = data.optString("list_create_listid")
    if (owner.toLongOrNull()?.let { it > 0 } == true && list.toLongOrNull()?.let { it > 0 } == true) add("creator:$owner:$list")
}

internal fun kugouAlbumId(collection: SourceCollection): String? =
    kugouAlbumId(collection.stableId, collection.identity.remoteId,
        runCatching { JSONObject(collection.payload.encoded) }.getOrNull())

/** 从不同入口和云目录记录中提取酷狗纯数字专辑 ID（兼容 album:、kugou-album-、实体载荷及云目录 source=2）。 */
internal fun kugouAlbumId(stableId: String, remoteId: String? = null, data: JSONObject? = null): String? {
    val fromRemote = remoteId.orEmpty().trim().let { remote ->
        when {
            remote.startsWith("album:") -> remote.removePrefix("album:")
            remote.startsWith("album-") -> remote.removePrefix("album-")
            else -> ""
        }
    }.takeIf(::isPositiveNumericId)
    if (fromRemote != null) return fromRemote
    val fromStable = when {
        stableId.startsWith("kugou-album:") -> stableId.removePrefix("kugou-album:")
        stableId.startsWith("kugou-album-") -> stableId.removePrefix("kugou-album-")
        stableId.startsWith("$KUGOU_SOURCE_ID:album:") -> stableId.removePrefix("$KUGOU_SOURCE_ID:album:")
        stableId.startsWith("kugou:album:") -> stableId.removePrefix("kugou:album:")
        else -> ""
    }.trim().takeIf(::isPositiveNumericId)
    if (fromStable != null) return fromStable
    if (data == null) return null
    if (data.optString("templateEntityKind") == "album") {
        data.optString("templateEntityId").trim().takeIf(::isPositiveNumericId)?.let { return it }
    }
    kugouPositiveNumericField(data, "album_id", "albumid")?.let { return it }
    if (data.optInt("source") == 2 || data.optJSONArray("authors") != null) {
        kugouPositiveNumericField(data, "musiclib_id", "list_create_listid")?.let { return it }
    }
    return null
}

internal fun kugouPositiveNumericField(data: JSONObject, vararg keys: String): String? =
    keys.firstNotNullOfOrNull { key ->
        data.opt(key)?.takeUnless { it == JSONObject.NULL }?.toString()?.trim()?.takeIf(::isPositiveNumericId)
    }

private fun isPositiveNumericId(value: String): Boolean =
    value.isNotBlank() && value.toLongOrNull()?.let { it > 0 } == true

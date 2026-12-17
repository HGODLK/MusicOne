package com.musicone.source.kugou

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class KugouLibraryFeaturesTest {
    @Test fun favoriteAliasesIncludeBothGlobalKeysAndIgnoreMissingCreatorIdentity() {
        val public = kugouCollectionFavoriteKeys("public", JSONObject().put("global_collection_id", "g1"))
        val saved = kugouCollectionFavoriteKeys("saved", JSONObject().put("global_collection_id", 0).put("list_create_gid", "g1"))
        assertTrue(public.intersect(saved).contains("global:g1"))
        assertEquals(setOf("empty"), kugouCollectionFavoriteKeys("empty", JSONObject()
            .put("global_collection_id", 0).put("list_create_userid", 0).put("list_create_listid", 0)))
        assertTrue(kugouCollectionFavoriteKeys("copy", JSONObject().put("list_create_userid", 42)
            .put("list_create_listid", 8)).contains("creator:42:8"))
    }

    @Test fun albumFavoriteAliasesMatchCloudDirectoryAndAllEntryIdFormats() {
        val cloud = kugouCollectionFavoriteKeys("kugou-cloudlist:10", JSONObject()
            .put("source", 2).put("musiclib_id", 5566).put("authors", JSONArray()))
        val search = kugouCollectionFavoriteKeys("kugou-album:5566", null, remoteId = "album:5566")
        val related = kugouCollectionFavoriteKeys("kugou-album-5566", JSONObject()
            .put("templateEntityKind", "album").put("templateEntityId", "5566"))
        val bridged = kugouCollectionFavoriteKeys("$KUGOU_SOURCE_ID:album:5566", null)
        assertTrue("album:5566" in cloud)
        assertTrue("album:5566" in search)
        assertTrue("album:5566" in related)
        assertTrue("album:5566" in bridged)
        assertNull(kugouAlbumId("kugou-cloudlist:10", "cloudlist:10", JSONObject().put("source", 1).put("list_create_listid", 5566)))
    }
}

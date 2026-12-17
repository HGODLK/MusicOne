package com.musicone.source.kugou

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KugouFavoriteHashTest {
    // 收藏项编号缺失（原先会整条丢弃，导致红心消失）不能影响回读判定。
    @Test fun missingFavoriteIdDoesNotDropTheEntry() {
        assertEquals("ABCDEF", JSONObject("""{"FileHash":"ABCDEF"}""").kugouFavoriteHash())
        assertEquals("ABCDEF", JSONObject("""{"FileHash":"ABCDEF","ID":999}""").kugouFavoriteHash())
    }

    // 只返回高阶档位字段时仍要能判定，不能只认 FileHash。
    @Test fun fallsBackToOtherQualityHashes() {
        assertEquals("hq", JSONObject("""{"HQFileHash":"hq"}""").kugouFavoriteHash())
        assertEquals("sq", JSONObject("""{"SQFileHash":"sq"}""").kugouFavoriteHash())
        assertEquals("legacy", JSONObject("""{"hash":"legacy"}""").kugouFavoriteHash())
    }

    @Test fun blanksAndAllZeroPlaceholdersAreIgnored() {
        assertNull(JSONObject("""{"FileHash":" ","HQFileHash":"null","SQFileHash":""}""").kugouFavoriteHash())
        assertEquals("ABCDEF", JSONObject("""{"FileHash":"00000000000000000000000000000000","hash":"ABCDEF"}""").kugouFavoriteHash())
    }

    // 同时存在 hash 与 HQFileHash 时，优先与 toKugouTrack 一致选取主 hash。
    @Test fun prefersPrimaryHashOverHigherQualityHash() {
        assertEquals("MAINHASH", JSONObject("""{"hash":"MAINHASH","HQFileHash":"HQHASH"}""").kugouFavoriteHash())
    }
}

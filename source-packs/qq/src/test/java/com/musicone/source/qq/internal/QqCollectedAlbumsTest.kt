package com.musicone.source.qq.internal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class QqCollectedAlbumsTest {
    private val cookie = "uin=o10001; qqmusic_key=W_X_key"

    @Test fun readUsesProfileOrderAssetReqType2AndPagingRange() {
        val url = qqCollectedAlbumReadUrl("10001", 50, 50)
        val uri = URI(url)
        assertEquals("/fav/fcgi-bin/fcg_get_profile_order_asset.fcg", uri.path)
        val query = uri.rawQuery.split('&').associate {
            val pair = it.split('=', limit = 2)
            pair[0] to pair.getOrElse(1) { "" }
        }
        assertEquals("2", query["reqtype"])
        assertEquals("205360956", query["cid"])
        assertEquals("10001", query["userid"])
        assertEquals("10001", query["loginUin"])
        assertEquals("50", query["sin"])
        assertEquals("99", query["ein"])
    }

    @Test fun writeUsesFavAlbumOrCancelWithMidArray() {
        val fav = qqCollectedAlbumWriteRequest(cookie, "002abc", true).getJSONObject("req_0")
        assertEquals("music.musicasset.AlbumFavWrite", fav.getString("module"))
        assertEquals("FavAlbum", fav.getString("method"))
        assertEquals("002abc", fav.getJSONObject("param").getJSONArray("v_albumMid").getString(0))
        val cancel = qqCollectedAlbumWriteRequest(cookie, "002abc", false).getJSONObject("req_0")
        assertEquals("CancelFavAlbum", cancel.getString("method"))
    }

    @Test fun parsesAlbumsUsingTheSameIdAsSearchAlbums() {
        val page = parseQqCollectedAlbumPage(albumPage(total = 45, items = listOf(albumItem("001a", "专辑A", "歌手甲", 12))))
        assertEquals(45, page.total)
        assertEquals(1, page.received)
        val album = page.albums.single()
        assertEquals("qq-album-001a", album.id)
        assertEquals("专辑A", album.title)
        assertEquals("歌手甲", album.subtitle)
        assertEquals(12, album.count)
        assertEquals("https://y.gtimg.cn/music/photo_new/T002R500x500M000001a.jpg", album.artworkUrl)
    }

    @Test fun stripsJsonpWrapperAndFallsBackToUrlField() {
        val wrapped = "callback(${albumPage(total = 1, items = listOf(
            albumItem("002b", "专辑B", "歌手乙", 8).put("url", "//y.gtimg.cn/music/photo_new/custom.jpg"),
        ))})"
        val album = parseQqCollectedAlbumPage(wrapped).albums.single()
        assertEquals("https://y.gtimg.cn/music/photo_new/custom.jpg", album.artworkUrl)
    }

    @Test fun itemsWithoutMidAreSkippedButStillAdvanceTheOffset() {
        val page = parseQqCollectedAlbumPage(albumPage(total = 2, items = listOf(
            JSONObject().put("albumname", "无ID"),
            albumItem("b1", "专辑B", "歌手", 3),
        )))
        assertEquals(2, page.received)
        assertEquals(listOf("qq-album-b1"), page.albums.map { it.id })
    }

    @Test fun pagesByReceivedCountUntilTotalIsReached() {
        val requestedOffsets = mutableListOf<Int>()
        val albums = collectedQqAlbums(cookie, "10001") { url ->
            val offset = URI(url).rawQuery.split('&').first { it.startsWith("sin=") }.substringAfter('=').toInt()
            requestedOffsets += offset
            when (offset) {
                0 -> albumPage(total = 3, items = listOf(albumItem("a1", "甲", "x", 1), albumItem("a2", "乙", "x", 1)))
                2 -> albumPage(total = 3, items = listOf(albumItem("a3", "丙", "x", 1)))
                else -> error("不应继续请求 sin=$offset")
            }
        }
        assertEquals(listOf(0, 2), requestedOffsets)
        assertEquals(listOf("qq-album-a1", "qq-album-a2", "qq-album-a3"), albums.map { it.id })
    }

    @Test fun stopsWhenServerReturnsAnEmptyPage() {
        var calls = 0
        val albums = collectedQqAlbums(cookie, "10001") {
            calls++
            albumPage(total = 50, items = emptyList())
        }
        assertEquals(1, calls)
        assertTrue(albums.isEmpty())
    }

    @Test fun readFailureThrowsWithErrorCodeInsteadOfReturningEmpty() {
        val failed = JSONObject().put("code", 1000).put("data", JSONObject()).toString()
        val error = assertThrows(PlatformApiException::class.java) { parseQqCollectedAlbumPage(failed) }
        assertEquals(1000, error.apiCode)
        assertTrue(error.message.orEmpty().contains("1000"))
    }

    @Test fun readWithoutLoginIsRejectedBeforeAnyRequest() {
        assertThrows(PlatformApiException::class.java) { collectedQqAlbums("", "10001") { error("不应发出请求") } }
    }

    @Test fun albumMidExtractionSupportsAllEntryIdFormats() {
        assertEquals("001m", qqAlbumMidOrNull("qq-album-001m", null, null))
        assertEquals("002m", qqAlbumMidOrNull("com.musicone.source.qq:album:002m", null, null))
        assertEquals("003m", qqAlbumMidOrNull("qq:album:003m", null, null))
        assertEquals("004m", qqAlbumMidOrNull("other", "album:004m", null))
        assertEquals("005m", qqAlbumMidOrNull("other", "x",
            JSONObject().put("templateEntityKind", "album").put("templateEntityId", "005m").toString()))
        assertNull(qqAlbumMidOrNull("qq-123456", "123456", null))
    }

    @Test fun writeSucceedsOnlyWhenResultIsZero() {
        requireQqCollectedAlbumWriteSuccess(writeResponse(result = 0))
        assertThrows(PlatformApiException::class.java) { requireQqCollectedAlbumWriteSuccess(writeResponse(result = -1, reason = "失败")) }
        assertThrows(PlatformApiException::class.java) { requireQqCollectedAlbumWriteSuccess(JSONObject().put("code", -1)) }
    }

    private fun albumPage(total: Int, items: List<JSONObject>): String = JSONObject()
        .put("code", 0)
        .put("data", JSONObject()
            .put("totalalbum", total)
            .put("albumlist", JSONArray(items)))
        .toString()

    private fun albumItem(mid: String, name: String, singer: String, songs: Int): JSONObject = JSONObject()
        .put("albumid", 1L).put("albummid", mid).put("albumname", name).put("singername", singer).put("songnum", songs)

    private fun writeResponse(result: Int, reason: String = ""): JSONObject = JSONObject()
        .put("code", 0)
        .put("req_0", JSONObject().put("code", 0).put("data", JSONObject().put("result", result).put("reason", reason)))
}

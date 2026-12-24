package com.musicone.source.netease

import com.musicone.source.sdk.SourceEntityRef
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseArtistImagesTest {
    private val artist = JSONObject().put("id", 6452).put("name", "歌手")
    private val reference = SourceEntityRef("6452", "歌手", "artist")
    private fun detail() = JSONObject().put("artist", artist).parseArtistProfile()
    private fun hit() = JSONObject().put("result", JSONObject().put("artists", JSONArray().put(artist)))
        .parseSearchArtists().single().toEntity()

    @Test fun searchMenuAndProfileUseSquareAvatarAndSeparateBackground() {
        artist.put("picUrl", "http://p1.music.126.net/wide.jpg").put("img1v1Url", "//p2.music.126.net/avatar.jpg")
        val search = hit()
        val profile = detail().toEntity(reference)
        assertEquals("https://p2.music.126.net/avatar.jpg", profile.artwork.url)
        assertEquals(profile.artwork.url, search.artwork.url)
        assertEquals(profile.artwork.url, JSONObject(search.reference.payload.encoded).getString("artworkUrl"))
        assertEquals("https://p1.music.126.net/wide.jpg", JSONArray(profile.attributes.getValue("backgrounds")).getString(0))
    }

    @Test fun missingImageFallsBackWithoutPublishingNullText() {
        val url = "https://p1.music.126.net/one.jpg"
        for (key in listOf("picUrl", "img1v1Url")) {
            artist.put("picUrl", JSONObject.NULL).put("img1v1Url", "null").put(key, url)
            val profile = detail().toEntity(reference)
            assertEquals(url, profile.artwork.url)
            assertEquals(url, JSONArray(profile.attributes.getValue("backgrounds")).getString(0))
        }
        val search = hit()
        artist.put("picUrl", " ").put("img1v1Url", JSONObject.NULL)
        assertNull(detail().toEntity(reference).artwork.url)
        assertEquals("[]", detail().toEntity(reference).attributes["backgrounds"])
        assertEquals(url, detail().toEntity(search.reference).artwork.url)
    }
}

package com.musicone.source.netease

import com.musicone.source.sdk.*
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseRecentPlaylistsTest {
    private fun entry(id: Long, time: Long, name: String = "歌单$id") =
        """{"playTime":$time,"data":{"id":$id,"name":"$name","trackCount":3,"coverImgUrl":"http://p1.music.126.net/a.jpg"}}"""
    private fun parse(vararg entries: String) =
        JSONObject("""{"data":{"list":[${entries.joinToString(",")}]}}""").parseRecentPlaylists("7")

    private fun collection(id: String, favorites: Boolean = false, format: String = "netease.playlist", payload: String = "{}") =
        SourceCollection(TrackIdentity(NETEASE_SOURCE_ID, "7", id), "netease-$id", "通勤", "", "", 12, SourceArtwork("https://a/b.jpg"),
            false, favorites, SourcePayload(format, 1, payload))
    private val track = SourceTrackDetails(SourceTrack(TrackIdentity(NETEASE_SOURCE_ID, "7", "11"), "歌", listOf("人"), null),
        "netease-11", payload = SourcePayload("netease.track", 1, """{"albumId":"5"}"""))

    @Test fun mergesByLatestPlayAndKeepsOneCardPerPlaylist() {
        val merged = mergeRecentPlaylists(parse(entry(1, 100, "官方名"), entry(2, 300)), parse(entry(1, 500, "旧名"), entry(3, 200)))
        assertEquals(listOf("netease-1", "netease-2", "netease-3"), merged.map { it.id })
        assertEquals("官方名", merged.first().title)
    }

    @Test fun originSurvivesPayloadAndKeepsTrackData() {
        val marked = track.withPlaylistOrigin(collection("99"))
        assertEquals(99L, marked.playlistOrigin()?.optLong("id"))
        assertEquals("5", marked.toNetease().albumId)
        assertNull(track.playlistOrigin())
    }

    @Test fun favoritesAndAlbumsAreNotMarked() {
        assertNull(track.withPlaylistOrigin(collection("99", favorites = true)).playlistOrigin())
        assertNull(track.withPlaylistOrigin(collection("99", format = "netease.album", payload = """{"albumId":"99"}""")).playlistOrigin())
    }

    @Test fun storeSeparatesAccountsAndMovesReplayedPlaylistFirst() {
        val file = Files.createTempDirectory("netease-recent").resolve("p.json").toFile()
        val store = NeteaseRecentPlaylistStore(file)
        fun origin(id: String) = requireNotNull(track.withPlaylistOrigin(collection(id)).playlistOrigin())
        store.record("7", origin("1"), 10); store.record("7", origin("2"), 20); store.record("7", origin("1"), 30)
        val values = NeteaseRecentPlaylistStore(file).load("7")
        assertEquals(listOf("netease-1" to 30L, "netease-2" to 20L), values.map { it.playlist.id to it.playedAt })
        assertEquals("通勤", values.first().playlist.title)
        assertTrue(store.load("8").isEmpty())
    }

    @Test fun scrobbleCarriesPlaylistId() {
        assertEquals("id=99", neteaseStartPlayBody(1L, 99L).getString("content"))
        assertEquals(99L, neteasePlayBody(1L, 5L, "ui", 99L).getLong("sourceId"))
    }

    @Test fun savedAlbumsAreReadFromData() {
        val albums = JSONObject("""{"code":200,"count":1,"data":[{"id":5,"name":"专辑","size":9,"artists":[{"name":"人"}]}]}""").parseSubscribedAlbums()
        assertEquals(listOf("专辑" to "人"), albums.map { it.name to it.artistName })
    }

    @Test fun similarTitleFollowsQqWordingAndTrimsLongNames() {
        assertEquals("听「晴天」也会喜欢", neteaseSimilarFallbackTitle("晴天"))
        assertEquals("听「一二三四五六七八九十甲乙…」也会喜欢", neteaseSimilarFallbackTitle("一二三四五六七八九十甲乙丙丁戊己"))
    }
}

package com.musicone.source.netease

import com.musicone.source.sdk.SourcePlaybackSessionEndReason
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NeteaseScrobbleTest {
    private fun logOf(action: String, body: JSONObject): JSONObject {
        val payload = JSONObject(neteaseScrobblePayload(action, body))
        val logs = JSONArray(payload.getString("logs"))
        assertEquals(1, logs.length())
        return logs.getJSONObject(0)
    }

    @Test fun startPlayLogKeepsTheClientlogFields() {
        val entry = logOf("startplay", neteaseStartPlayBody(1481390662L))
        assertEquals("startplay", entry.getString("action"))
        val body = entry.getJSONObject("json")
        assertEquals(1481390662L, body.getLong("id"))
        assertEquals("song", body.getString("type"))
        assertEquals("1", body.getString("mainsite"))
        assertEquals("1", body.getString("mainsiteWeb"))
        assertEquals("id=0", body.getString("content"))
    }

    @Test fun playLogCarriesListenedSecondsAndEnd() {
        val body = logOf("play", neteasePlayBody(1481390662L, 241L, "playend")).getJSONObject("json")
        assertEquals(1481390662L, body.getLong("id"))
        assertEquals(241L, body.getLong("time"))
        assertEquals("playend", body.getString("end"))
        assertEquals("song", body.getString("type"))
        assertEquals("list", body.getString("source"))
        assertEquals(0, body.getInt("sourceId"))
        assertEquals(0, body.getInt("download"))
        assertEquals(0, body.getInt("wifi"))
        assertEquals("1", body.getString("mainsite"))
        assertEquals("1", body.getString("mainsiteWeb"))
        assertEquals("id=0", body.getString("content"))
    }

    @Test fun playLogNeverSendsNegativeSeconds() {
        val body = neteasePlayBody(1L, -5L, "ui")
        assertEquals(0L, body.getLong("time"))
    }

    @Test fun endReasonMapsToOfficialEndValues() {
        assertEquals("playend", neteaseScrobbleEnd(SourcePlaybackSessionEndReason.COMPLETED))
        assertEquals("ui", neteaseScrobbleEnd(SourcePlaybackSessionEndReason.SWITCHED))
        assertEquals("ui", neteaseScrobbleEnd(SourcePlaybackSessionEndReason.STOPPED))
        assertEquals("exception", neteaseScrobbleEnd(SourcePlaybackSessionEndReason.ERROR))
        assertEquals("interrupt", neteaseScrobbleEnd(SourcePlaybackSessionEndReason.RELEASED))
        assertEquals("interrupt", neteaseScrobbleEnd(null))
    }
}
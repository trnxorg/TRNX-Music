package org.trnx.music.spotify

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WebStateTest {
    @Test fun noSeekOrTrackIdInferredFromAPlayingPage() {
        val state = JSONObject("""{"playing":true,"title":"Radio","actions":["PAUSE","SEEK","unknown"],
            "position":1300,"uri":"spotify:playlist:2up3OPMp9Tb4dAKM2erWXQ","cover":"https://example.com/image/x"}""")
            .toNowPlaying()
        assertTrue(state.playing)
        assertEquals(1300L, state.position)
        assertEquals(setOf(Transport.PAUSE), state.capabilities)
        assertEquals("", state.uri)
        assertEquals("", state.cover)
    }

    @Test fun honorsOnlyReportedButtonsAndBoundsOfTheCurrentSong() {
        val id = "spotify:track:2up3OPMp9Tb4dAKM2erWXQ"
        val raw = JSONObject("""{"uri":"$id","actions":["PLAY","SEEK"],"duration":1200,
            "position":1500,"cover":"https://i.scdn.co/image/abc"}""")
        val state = raw.toNowPlaying()
        assertEquals(id, state.uri)
        assertEquals(setOf(Transport.PLAY, Transport.SEEK), state.capabilities)
        assertEquals(1200L, state.position)
        assertEquals("https://i.scdn.co/image/abc", state.cover)
        assertEquals(0L, raw.put("position", -1).toNowPlaying().position)
        assertTrue(JSONObject().toNowPlaying().capabilities.isEmpty())
    }
}

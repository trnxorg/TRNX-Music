package io.github.audiz.trnx

import org.json.JSONObject
import kotlin.test.*

class SoundCloudMixTest {
    @Test fun onlySafePersonalPlaylistsAreSelectable() {
        fun card(id: String, kind: String = "system-playlist") =
            """{"kind":"$kind","title":"Test","urn":"soundcloud:system-playlists:$id"}"""
        val items = listOf(card("weekly:123"), card("weekly:123"), card("new-for-you:123"),
            card("artist-stations:12"), card("personalized-tracks:1:2"), card("your-moods:relax:2"), card("trending-by-genre:rock"),
            card("weekly:1?next"), card("weekly:../../path"), card("weekly:1", "track"))
        val home = JSONObject("""{"collection":[{"title":"Recently Played","items":{"collection":[${card("artist-stations:13")}]}},
            {"items":{"collection":[${items.joinToString()}]}}]}""")
        assertEquals(listOf("personalized-tracks", "your-moods", "artist-stations"),
            SoundCloudProtocol.mixes(home).map { SoundCloudProtocol.mixType(it.urn) })
        assertNull(SoundCloudProtocol.mixType("https://example.com/tracks/1"))
    }
}

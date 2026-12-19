package io.github.audiz.trnx

import org.json.JSONObject
import kotlin.test.*

class SoundCloudMixTest {
    @Test fun personalPlaylistsMustBeOfferedByDiscover() {
        fun playlists(vararg rows: String) = SoundCloudProtocol.mixes(
            JSONObject("""{"collection":[{"items":{"collection":[${rows.joinToString()}]}}]}""")
        )
        val weekly = """{"kind":"system-playlist","urn":"soundcloud:system-playlists:weekly:42","track_count":12}"""
        fun daily(count: Int) = """{"kind":"system-playlist","urn":"soundcloud:system-playlists:new-for-you:42","track_count":$count}"""
        val regular = """{"kind":"system-playlist","urn":"soundcloud:system-playlists:your-moods:relax:42","title":"Relax"}"""
        assertTrue(playlists().isEmpty())
        assertEquals(listOf("Relax"), playlists(regular, daily(0)).map { it.title })
        assertEquals(listOf("Weekly Wave", "Relax"), playlists(regular, weekly, daily(0)).map { it.title })
        assertEquals(listOf("Daily Drops"), playlists(daily(10)).map { it.title })
    }

    @Test fun onlySafePersonalPlaylistsAreSelectable() {
        fun card(id: String, kind: String = "system-playlist") =
            """{"kind":"$kind","title":"Test","urn":"soundcloud:system-playlists:$id"}"""
        val items = listOf(card("weekly:123"), card("weekly:123"), card("new-for-you:123"),
            card("artist-stations:12"), card("personalized-tracks:1:2"), card("your-moods:relax:2"), card("trending-by-genre:rock"),
            card("weekly:1?next"), card("weekly:../../path"), card("weekly:1", "track"))
        val home = JSONObject("""{"collection":[{"title":"Recently Played","items":{"collection":[${card("artist-stations:13")}]}},
            {"items":{"collection":[${items.joinToString()}]}}]}""")
        val mixes = SoundCloudProtocol.mixes(home)
        assertEquals(listOf("weekly", "new-for-you", "personalized-tracks", "your-moods", "artist-stations"),
            mixes.map { SoundCloudProtocol.mixType(it.urn) })
        assertEquals(listOf("Weekly Wave", "Daily Drops"), mixes.take(2).map { it.title })
        assertNull(SoundCloudProtocol.mixType("https://example.com/tracks/1"))
    }
}

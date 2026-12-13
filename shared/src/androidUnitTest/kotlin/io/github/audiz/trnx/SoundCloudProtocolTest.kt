package io.github.audiz.trnx

import io.github.audiz.soundcloud.SoundCloud
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.*

class SoundCloudProtocolTest {
    private val api = SoundCloudProtocol
    private fun entry(preset: String = "aac_160k", quality: String = "sq", protocol: String = "hls") =
        JSONObject().put("preset", preset).put("quality", quality)
            .put("url", "https://api-v2.soundcloud.com/media/1/$preset/stream/$protocol")
            .put("format", JSONObject().put("protocol", protocol))
    private fun track(vararg formats: JSONObject) = JSONObject()
        .put("id", 3210000002L).put("duration", 210200).put("full_duration", 210250)
        .put("user", JSONObject().put("username", "Artist"))
        .put("title", "Test").put("media", JSONObject().put("transcodings", JSONArray(formats.toList())))

    @Test fun bestStreamIsIndependentOfAuthorDownloadPermission() {
        val raw = track(entry("aac_96k"), entry(), entry("aac_256k", "hq"))
        val row = assertNotNull(api.track(raw))
        assertEquals("sc:3210000002", row.track.id)
        assertEquals("Artist", row.track.artists.single().name)
        assertEquals(256, row.format.kbps)
        assertTrue(row.format.high)
        assertFalse(row.original)
        raw.put("downloadable", true).put("has_downloads_left", true)
        assertTrue(api.track(raw)!!.original)
        assertFalse(api.originalOffered(raw.put("has_downloads_left", false)))
    }

    @Test fun previewsAndUnavailableTracksNeverReachQueue() {
        assertNull(api.track(track(entry()).put("policy", "SNIP")))
        assertNull(api.track(track(entry()).put("policy", "BLOCK")))
        assertNull(api.track(track(entry()).put("duration", 30000)))
        assertNull(api.track(track(entry().put("duration", 30000))))
        assertNull(api.track(track(entry().put("snipped", true))))
        assertNull(api.track(track(entry().put("url", "https://api-v2.soundcloud.com/preview/9"))))
        assertNull(api.track(track(entry()).put("streamable", false)))
        assertNotNull(api.track(track(entry()).put("duration", 18000).put("full_duration", 18000)))
    }

    @Test fun noInferredPremiumOrUnknownBitrates() {
        val raw = track(entry("mp3_1_0", protocol = "progressive"))
        assertNull(api.track(raw)!!.format.kbps)
        assertFalse(api.track(raw)!!.format.high)
        assertEquals(96, api.track(track(entry("aac_96k")))!!.format.kbps)
        assertEquals(160, api.track(track(entry("aac_96k"), entry()))!!.format.kbps)
    }

    @Test fun skipsProtectedAndAdaptiveTracksAndKeepsClearFallback() {
        val protected = entry("aac_256k", "hq", "cbc-encrypted-hls")
        assertNull(api.track(track(protected, entry("abr_sq"))))
        assertEquals(160, api.track(track(protected, entry(), entry("aac_256k", "hq").put("snipped", true)))!!.format.kbps)
    }

    @Test fun sessionAndRedirectsStayOnTrustedHosts() {
        for (invalid in listOf("http://api-v2.soundcloud.com/x", "https://api-v2.soundcloud.com.attacker.test/x",
            "https://api-v2.soundcloud.com@host.test/x", "https://api-v2.soundcloud.com:3000/x",
            "https://localhost/", "https://not-sndcdn.com/x")) {
            assertNull(api.apiUrl(invalid))
            assertNull(api.mediaUrl(invalid))
            assertNull(api.track(track(entry().put("url", invalid))))
        }
        assertNotNull(api.mediaUrl("https://playback.media-streaming.soundcloud.cloud/a.m3u8"))
        assertNotNull(api.mediaUrl("https://cf-media.sndcdn.com/music.mp3"))
        assertNull(api.apiUrl("https://cf-media.sndcdn.com/music.mp3"))
    }

    @Test fun cleanPublicLinksOnly() {
        assertEquals("https://soundcloud.com/a/b", api.link("https://m.soundcloud.com/a/b?si=123#t").toString())
        assertFailsWith<IllegalArgumentException> { api.link("https://soundcloud.com/a/b/s-private") }
        assertFailsWith<IllegalArgumentException> { api.link("https://soundcloud.com.bad.example/a/b") }
        assertEquals("/a/sets/demo", api.link("https://soundcloud.com/a/sets/demo").encodedPath)
    }

    @Test fun originalFileUsesProvidedContainerAndNeverServerPath() {
        assertEquals("wav", api.extension("attachment; filename=\"../../record.WAV\"", null, "/audio"))
        assertEquals("flac", api.extension(null, "audio/flac", "/n"))
        assertNull(api.extension("attachment; filename=\"file.apk\"", "text/html", "/n"))
    }

    @Test fun catalogOmitsEmptyAlbumsButKeepsPartiallyDescribedCollections() {
        val raw = JSONObject().put("title", "A").put("id", 12L).put("track_count", 1)
        val entries = JSONArray().put(track(entry()).put("policy", "SNIP"))
        raw.put("tracks", entries)
        assertNull(api.album(raw))
        raw.put("track_count", 2)
        assertNotNull(api.album(raw))
        entries.put(track(entry()))
        assertEquals(1, api.album(raw)?.trackCount)
    }

    @Test fun albumsHaveDistinctStableIds() {
        assertEquals(42L, SoundCloud.albumId(SoundCloud.albumMarker(42L)))
        for (id in listOf(1L, -10L, -4_000_000_000_000_005L, Long.MIN_VALUE)) assertNull(SoundCloud.albumId(id))
    }
}

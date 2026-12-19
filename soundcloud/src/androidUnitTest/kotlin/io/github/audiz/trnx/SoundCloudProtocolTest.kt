package io.github.audiz.trnx

import io.github.audiz.soundcloud.CloudIds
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

    @Test fun exportSkipsWidevineAndNeverPromotesAPreview() {
        val choices = track(entry("aac_256k", "hq", "ctr-encrypted-hls"),
            entry("aac_160k").put("snipped", true), entry("mp3_128k", protocol = "progressive"))
        val clear = api.exportChoices(choices).single()
        assertFalse(clear.widevine)
        assertEquals("MP3", clear.format.codec)
        assertTrue(api.exportChoices(choices.put("policy", "SNIP")).isEmpty())
    }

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

    @Test fun widevineRequiresDeviceSupportAndFullCtrStream() {
        val ctr = entry("aac_160k", protocol = "ctr-encrypted-hls")
        val media = track(ctr, entry(protocol = "cbc-encrypted-hls"))
        assertTrue(api.choices(media, widevine = false).isEmpty())
        val selected = api.choices(media, widevine = true).single()
        assertTrue(selected.widevine && selected.hls)
        assertFalse(api.choices(track(ctr, entry()), widevine = true).first().widevine)
        assertTrue(api.choices(track(ctr).put("policy", "SNIP"), widevine = true).isEmpty())
        assertTrue(api.choices(track(ctr.put("snipped", true)), widevine = true).isEmpty())
    }

    @Test fun licenseGrantCannotBeAttachedToUnrelatedMedia() {
        val valid = api.mediaUrl("https://playback.media-streaming.soundcloud.cloud/cenc/x/playlist.m3u8")!!
        assertFalse(SoundCloudPlayback.authorize(valid, ""))
        assertFalse(SoundCloudPlayback.authorize(valid.newBuilder().host("other.test").build(), "test"))
        assertFalse(SoundCloudPlayback.authorize(valid.newBuilder().encodedPath("/cbcs/x").build(), "test"))
        assertTrue(SoundCloudPlayback.authorize(valid, "test"))
        SoundCloudPlayback.clear()
    }

    @Test fun skipsFairPlayAndAdaptiveTracksAndKeepsClearFallback() {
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

    private fun album(id: Long, entries: List<JSONObject>) = JSONObject().put("title", "Album $id")
        .put("id", id).put("track_count", entries.size).put("tracks", JSONArray(entries))

    @Test fun catalogRequiresConfirmedFullTrackEvenWithPartialAlbums() = kotlinx.coroutines.runBlocking {
        val preview = track(entry()).put("policy", "SNIP")
        val protected = track(entry(protocol = "cbc-encrypted-hls"))
        val stub = JSONObject().put("id", 72).put("policy", "MONETIZE")
        val sets = listOf(album(1, listOf(preview, protected)), album(2, listOf(protected, stub)),
            album(3, listOf(preview, track(entry()))))
        assertEquals(listOf("Album 3"), api.searchableAlbums(sets) {
            assertEquals(listOf(72L), it)
            listOf(track(entry(protocol = "cbc-encrypted-hls")).put("id", 72))
        }.map { it.title })
        val found = api.searchableAlbums(sets) { listOf(track(entry()).put("id", 72)) }
        assertEquals(listOf("Album 2", "Album 3"), found.map { it.title })
        assertEquals(listOf(1, 1), found.map { it.trackCount })
    }

    @Test fun albumLookupIsBoundedAndSharesTheBatchAcrossAlbums() = kotlinx.coroutines.runBlocking {
        val many = (1..100).map { JSONObject().put("id", it) }
        val second = listOf(JSONObject().put("id", 11).put("policy", "SNIP"),
            JSONObject().put("id", 700), JSONObject().put("id", 701).put("policy", "ALLOW"))
        var requests = 0
        val rows = api.searchableAlbums(listOf(album(1, many), album(2, second))) { ids ->
            requests++
            assertEquals(listOf(1L, 701L, 2L, 700L), ids.take(4))
            assertEquals(40, ids.size)
            listOf(track(entry()).put("id", 701))
        }
        assertEquals(1, requests)
        assertEquals("Album 2", rows.single().title)
        assertEquals(0, rows.single().trackCount)
    }

    @Test fun confirmedAlbumsAndKnownPreviewsNeedNoExtraRequest() = kotlinx.coroutines.runBlocking {
        val good = album(1, listOf(track(entry()), JSONObject().put("id", 54)))
        val unavailable = album(2, listOf(JSONObject().put("id", 42).put("policy", "SNIP")))
        val rows = api.searchableAlbums(listOf(good, unavailable)) { error("Unexpected call") }
        assertEquals("Album 1", rows.single().title)
    }

    private fun release(id: Long, policy: String) = track(entry())
        .put("id", id).put("user_id", 9L).put("policy", policy)
        .put("publisher_metadata", JSONObject().put("isrc", "GBDUW0000053")
            .put("upc_or_ean", "0724384960650").put("artist", "Artist")
            .put("album_title", "Release").put("explicit", false))

    @Test fun duplicatePublicationKeepsItsOwnIdentityAndDownloadPermission() {
        val snippet = release(1, "SNIP").put("downloadable", true)
        val full = release(2, "MONETIZE")
        assertEquals("Artist Test", api.duplicateQuery(snippet))
        assertNull(api.duplicateQuery(full))
        assertNull(api.duplicateQuery(release(3, "BLOCK")))
        val result = assertNotNull(api.fullPublication(snippet, listOf(snippet, full)))
        assertEquals("sc:2", result.track.id)
        assertFalse(result.original)
    }

    @Test fun noGuessingBasedOnArtistOrTitle() {
        val snippet = release(1, "SNIP")
        fun variant() = release(2, "MONETIZE")
        val unrelated = listOf(variant().put("user_id", 18), variant().put("full_duration", 210200),
            variant().put("title", "Test (Remix)"), release(3, "SNIP"),
            variant().apply { getJSONObject("publisher_metadata").remove("isrc") },
            variant().apply { getJSONObject("publisher_metadata").put("isrc", "GBDUW0000054") },
            variant().apply { getJSONObject("publisher_metadata").put("explicit", true) },
            variant().apply { getJSONObject("publisher_metadata").put("upc_or_ean", "0724384960651") })
        assertNull(api.fullPublication(snippet, unrelated))
        assertNull(api.duplicateQuery(track(entry()).put("policy", "SNIP")))
    }

    @Test fun albumsHaveDistinctStableIds() {
        assertEquals(42L, CloudIds.albumId(CloudIds.albumMarker(42L)))
        for (id in listOf(1L, -10L, -4_000_000_000_000_005L, Long.MIN_VALUE)) assertNull(CloudIds.albumId(id))
    }

    @Test fun relatedKeepsOnlyDistinctFullSongsOtherThanTheSeed() {
        val rows = JSONArray().put(track(entry())).put(track(entry()))
            .put(track(entry()).put("id", 1))
            .put(track(entry()).put("id", 2).put("policy", "SNIP"))
            .put(track(entry()).put("id", 3).put("duration", 30_000))
            .put(track(entry()).put("id", 4).put("duration", 3_600_000))
        for (raw in listOf(rows.toString(), JSONObject().put("collection", rows).toString())) {
            assertEquals("sc:3210000002", api.related(1, raw).single().track.id)
        }
    }
}

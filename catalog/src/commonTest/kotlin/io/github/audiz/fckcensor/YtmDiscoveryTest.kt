package io.github.audiz.fckcensor

import kotlinx.serialization.json.Json
import kotlin.test.*

class YtmDiscoveryTest {
    @Test
    fun radioHandlesDurationInSubtitleAndNestedArtwork() {
        val item = """{"playlistPanelVideoRenderer":{
            "videoId":" aB0123DEfg4 ","title":{"runs":[{"text":"Track"}]},
            "shortBylineText":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UC42"}}},
                {"text":" • "},{"text":"1:03:07"}]},
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"large"}]}}}
        }}"""
        val song = YtmDiscovery.radioTracks(Json.parseToJsonElement(item), "").single()
        assertEquals("aB0123DEfg4", song.videoId)
        assertEquals("Artist", song.artistName)
        assertEquals("UC42", song.artistBrowseId)
        assertEquals(3787L, song.durationSec)
        assertEquals("large", song.coverUrl)
    }

    @Test
    fun radioExplicitDurationWinsAndMinutesInTitleAreIgnored() {
        fun song(length: String) = YtmDiscovery.radioTracks(Json.parseToJsonElement("""
            {"playlistPanelVideoRenderer":{"videoId":"0123456789A","title":{"simpleText":"12:34"},
                "longBylineText":{"simpleText":"Artist • 3:14"},"lengthText":{"simpleText":"$length"}}}
        """), "").single()
        assertEquals(245L, song("4:05").durationSec)
        assertEquals(194L, song("").durationSec)
    }

    @Test
    fun radioSkipsSeedDuplicatesAndUnavailableTracks() {
        fun row(id: String, extra: String = "") = """{"playlistPanelVideoRenderer":{
            "title":{"simpleText":"Song"},"videoId":"$id","shortBylineText":{"runs":[{"text":"Artist"}]},
            "lengthText":{"simpleText":"3:02"},"thumbnail":{"thumbnails":[{"url":"cover"}]}$extra}}"""
        val seed = "abcdefghijk"
        val rows = listOf(row(seed), row("01234567890"), row("01234567890"),
            row("ABCDEFGHIJK", ""","isPlayable":false"""))
        val result = YtmDiscovery.radioTracks(Json.parseToJsonElement(rows.joinToString(",", "[", "]")), seed).single()
        assertEquals("01234567890", result.videoId)
        assertEquals("Artist", result.artistName)
        assertEquals("cover", result.coverUrl)
        assertEquals(182L, result.durationSec)
    }

    @Test
    fun playlistAndReleaseRoutesStaySeparate() {
        fun card(id: String) = """{"musicTwoRowItemRenderer":{"title":{"simpleText":"Same title"},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}}}"""
        val root = Json.parseToJsonElement(listOf("VL123", "MPREb_42", "VL123", "UC123", "VL456")
            .joinToString(",", "[", "]") { card(it) })
        assertEquals(listOf("VL123","VL456"), YtmDiscovery.collections(root, true).map { it.browseId })
        assertEquals("MPREb_42", YtmDiscovery.collections(root, false).single().browseId)
    }

    @Test
    fun artistReleasesUseAlbumIdsRealYearsAndLastThumbnail() {
        fun card(id: String, title: String, sub: String) = """{"musicTwoRowItemRenderer":{
          "navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}},"title":{"simpleText":"$title"},
          "subtitle":{"runs":[{"text":"$sub"}]},"thumbnailRenderer":{"musicThumbnailRenderer":{
          "thumbnail":{"thumbnails":[{"url":"tiny"},{"url":"cover"}]}}}}}"""
        val cards = listOf(
            card("MPREb_42", "Song", "Сингл • 2026"), card("MPREb_42", "Song", "Сингл • 2026"),
            card("MPREold", "Back catalogue", "Album • 2024"), card("MPREnew", "2026", "EP"),
            card("UCabc", "Other", "Artist"), card("UCseed", "Seed", "Artist"),
            card("VLpl", "Playlist", "2026"),
        )
        val page = Json.parseToJsonElement(cards.joinToString(",", "[", "]"))
        val result = YtmDiscovery.artistReleases(page, "UCseed", "Seed", 2026)
        assertEquals("MPREb_42", result.releases.single().externalBrowseId)
        assertEquals("cover", result.releases.single().coverUri)
        assertEquals("single", result.releases.single().type)
        assertEquals(listOf("Other" to "UCabc"), result.similarArtists)
    }

    @Test
    fun similarLookingArtistIsNotSubstituted() {
        val wrong = YtmCatalog.YtmArtist("UCfirst", "Daft Punk Tribute", null)
        val correct = YtmCatalog.YtmArtist("UCsecond", "Daft Punk", null)
        assertNull(YtmDiscovery.matchingArtist("Daft Punk", listOf(wrong)))
        assertEquals("UCsecond", YtmDiscovery.matchingArtist("DAFT PUNK", listOf(wrong, correct)))
    }

    @Test
    fun backgroundFailuresDoNotPoisonAnotherRouteOrSuccessfulManualRetry() {
        var now = 0L
        val gate = YtmBackgroundGate { now }
        gate.report(0, 403)
        gate.report(0, 0)
        assertTrue(gate.available)
        gate.report(0, 503)
        assertFalse(gate.available)
        now += 60_000L
        assertTrue(gate.available)
        gate.report(0, 429)
        assertFalse(gate.available)
        gate.report(0, 200)
        assertTrue(gate.available)
        gate.reset()
        gate.report(0, 429)
        assertTrue(gate.available)
    }
}

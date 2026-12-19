package io.github.audiz

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformShareTest {
    @Test
    fun exportKeepsDiagnosticsWithoutAccountHeadersLinksOrPairingSecrets() {
        val text = io.github.audiz.util.redactLogEntry(
            "HTTP 403 https://host/file?sig=private1\nCookie: sid=private2; abc=private3\n" +
                "Authorization: Bearer private4\nyamsync://pair?token=private5\n" +
                """{"access_token":"private6"}"""
        )
        assertFalse("private1" in text || "private2" in text || "private3" in text)
        assertFalse("private4" in text || "private5" in text || "private6" in text)
        assertTrue("HTTP 403" in text)
        assertTrue(sanitizeShareFileName("../tmp/../logs.txt") == "logs.txt")
    }


    @Test
    fun buildsCleanLinksForYandexTrackWithAndWithoutAlbumSuffix() {
        val caption = buildTrackShareCaption(
            title = "Track",
            artist = "Artist",
            trackId = "51990337:25442",
            includeLocalLink = true,
        )
        assertTrue("http://127.0.0.1:48293/track/51990337\n" in caption)
        assertTrue("yamsync://track/51990337\n" in caption)
        assertTrue("https://music.yandex.ru/track/51990337\n" in caption)
        assertFalse(":25442" in caption)
    }

    @Test
    fun omitsLocalPathsForDownloadedYouTubeOrPlainLocalTracks() {
        val caption = buildTrackShareCaption(
            title = "I Love You but I Don't Like You",
            artist = "Keep Shelly in Athens",
            trackId = "local:/home/nout/Music/YandexDownloader/YouTube/Keep Shelly in Athens/Keep Shelly in Athens — I Love You but I Don't Like You.m4a",
            includeLocalLink = true,
        )
        assertTrue(caption.startsWith("🎵 Keep Shelly in Athens — I Love You but I Don't Like You\n\n"))
        assertFalse("local:" in caption)
        assertFalse("/home/nout" in caption)
        assertFalse("127.0.0.1" in caption)
        assertFalse("yamsync://track/" in caption)
        assertFalse("music.yandex.ru" in caption)
        assertTrue("Слушайте вместе с TRNX Music" in caption)
    }

    @Test
    fun extractsYandexIdFromDownloadedFileWithSuffix() {
        val caption = buildTrackShareCaption(
            title = "Song",
            artist = "Artist",
            trackId = "local:/home/nout/Music/YandexDownloader/HQ/Artist/Artist — Song [51990337].mp3",
            includeLocalLink = false,
        )
        assertTrue("yamsync://track/51990337\n" in caption)
        assertTrue("https://music.yandex.ru/track/51990337\n" in caption)
        assertFalse("local:" in caption)
    }

    @Test
    fun buildsYouTubeMusicUrlInsteadOfBrokenYandexUrl() {
        val caption = buildTrackShareCaption(
            title = "Song",
            artist = "Artist",
            trackId = "yt:dQw4w9WgXcQ",
            includeLocalLink = true,
        )
        assertTrue("https://music.youtube.com/watch?v=dQw4w9WgXcQ\n" in caption)
        assertFalse("music.yandex.ru" in caption)
        assertFalse("yamsync://track/" in caption)
        assertFalse("127.0.0.1" in caption)
    }

    @Test
    fun omitsBrokenUrlsForSoundCloudTrack() {
        val caption = buildTrackShareCaption(
            title = "Song",
            artist = "Artist",
            trackId = "sc:123456789",
            includeLocalLink = true,
        )
        assertFalse("music.yandex.ru" in caption)
        assertFalse("yamsync://track/" in caption)
        assertFalse("127.0.0.1" in caption)
    }

    @Test
    fun onlySharesLinksForRecognizedTracks() {
        for (id in listOf(
            "yt:artist:UC123", "ytm:bad?url", "yt:browse:VL1",
            "local:/Music/YouTube/Artist/Track [1234].m4a",
            "local:/Music/HQ/Artist/Track [dz_123].flac",
        )) {
            val caption = buildTrackShareCaption("Song", "Artist", id)
            assertFalse("music.yandex.ru" in caption)
            assertFalse("music.youtube.com" in caption)
            assertFalse(id in caption)
        }
        val yt = buildTrackShareCaption("Song", "Artist", "ytm:dQw4w9WgXcQ")
        assertTrue("https://music.youtube.com/watch?v=dQw4w9WgXcQ" in yt)
        val dz = buildTrackShareCaption("Song", "Artist", "dz:1234")
        assertTrue("deezer.com/track/1234" in dz)
        assertFalse("music.yandex.ru" in dz)
    }
}

package io.github.audiz

import io.github.audiz.download.downloadFailure
import io.github.audiz.fckcensor.FckCensorControl
import io.github.audiz.fckcensor.FckCensorSettings
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.fckcensor.YtmMatcher
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.DownloadedAudioWriter
import io.github.audiz.player.DownloadedIndex
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.player.PlayerUiState
import io.github.audiz.player.audioLabel
import io.github.audiz.player.downloadKey
import io.github.audiz.player.titleWithoutDownloadId
import io.github.audiz.ui.nextSuggestion
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.*

class HandheldLibraryTest {
    @Test fun transitionNeverUsesNetworkHeadroomOrAStaleDuration() {
        assertFalse(io.github.audiz.player.withinFadeWindow(190_500L, 200_000L, 3_000L))
        assertTrue(io.github.audiz.player.withinFadeWindow(197_000L, 200_000L, 3_000L))
        assertFalse(io.github.audiz.player.withinFadeWindow(199_990L, 200_000L, 0L))
        assertFalse(io.github.audiz.player.withinFadeWindow(190_000L, 0L, 3_000L))
    }

    @Test fun defaultsAndMigration() {
        assertEquals(FckCensorControl.BOTH, FckCensorControl.fromSaved(null))
        assertEquals(FckCensorControl.BOTH, FckCensorControl.fromSaved("AGGRESSIVE"))
        assertEquals(FckCensorControl.DATABASE, FckCensorControl.fromSaved("DATABASE"))
        assertEquals(FckCensorControl.OFF, FckCensorControl.fromSaved("OFF"))
        assertFalse(FckCensorControl.LIBERTY.fck)
        assertFalse(FckCensorControl.DATABASE.liberty)
    }

    @Test fun contractDoesNotResolveToAnUnrelatedStream() = runBlocking {
        val track = FullTrackInfo(
            id = "79142127", title = "Контракт", version = "цензурная версия",
            artists = listOf(FullArtistInfo(id = 123, name = "Пошлая Молли")),
        )
        YtmFallback.registerTrack(track.id, track)
        YtmFallback.loadOverrides(mapOf(track.id to "aggr"))
        assertNull(YtmFallback.getOverride(track.id))
        val before = FckCensorSettings.control
        try {
            for (mode in FckCensorControl.entries) {
                FckCensorSettings.applyControl(mode)
                assertFalse(YtmFallback.isKnownCensoredTrack(track.id))
                assertNull(YtmFallback.resolve(track.id) { fail("unexpected external URL") })
            }
        } finally {
            FckCensorSettings.applyControl(before)
        }
    }

    @Test fun bracketedRemixIsOnlyAvailableForManualSelection() {
        val song = YtmMatcher.Candidate("wuAbpqTPM2I", "пошлая молли — контракт (slowed + reverb)", "bad memories", 180L)
        val artists = listOf("Пошлая Молли")
        assertTrue(YtmMatcher.pickRanked("Контракт", artists, 180000, listOf(song)).isEmpty())
        assertEquals(song, YtmMatcher.pickRanked("Контракт", artists, 0, listOf(song), allowEdits = true).single())
        assertFalse(YtmMatcher.isCensoredVersion("Song (uncensored)"))
        assertTrue(YtmMatcher.isCensoredVersion("Song (clean)"))
    }

    @Test fun searchDoesNotTrapFocus() {
        assertNull(nextSuggestion(-1, 0, true))
        assertNull(nextSuggestion(-1, 3, false))
        assertEquals(0, nextSuggestion(-1, 3, true))
        assertEquals(-1, nextSuggestion(0, 3, false))
        assertEquals(2, nextSuggestion(1, 3, true))
        assertNull(nextSuggestion(2, 3, true))
    }

    @Test fun playerHeartFollowsCatalogEntryInEveryLayout() {
        for (mobile in listOf(false, true)) {
            val wave = PlayerUiState(trackId = "79142127", isWave = true, isMobile = mobile)
            assertTrue(wave.canToggleFavorite)
            assertTrue(wave.copy(isPaused = true, isFavorite = true, isSavedToDisk = true).canToggleFavorite)
            val replaced = wave.copy(trackId = "79142127:42", isWave = false, playbackSource = "SoundCloud")
            assertTrue(replaced.canToggleFavorite)
            assertEquals(TrackLikeSource.YANDEX, trackLikeSource(replaced.trackId))
            for (id in listOf("sc:123", "dz:42", "ytm:abcdef")) {
                val track = PlayerUiState(trackId = id, isMobile = mobile, playbackSource = "Яндекс")
                assertTrue(track.canToggleFavorite)
                assertTrue(track.copy(isPaused = true, isFavorite = true).canToggleFavorite)
                assertFalse(track.copy(isLocalTrack = true).canToggleFavorite)
            }
        }
    }

    @Test fun playerHeartRequiresAValidCatalogId() {
        for (id in listOf(null, " ", "local:/Music/file.flac", "torrent:123", "dz:bad", "0")) {
            assertFalse(PlayerUiState(trackId = id, hasTrackCandidate = true).canToggleFavorite)
        }
    }

    @Test fun catalogFavoritesDoNotLeakIntoYandex() {
        for ((key, source) in listOf("sc:123" to TrackLikeSource.SOUNDCLOUD, "dz:123" to TrackLikeSource.DEEZER,
            "ytm:123" to TrackLikeSource.YOUTUBE)) {
            val row = FullTrackInfo(id = key, realId = "123", title = "Same numeric ID")
            assertEquals(key, row.favoriteId())
            assertEquals(source, trackLikeSource(row.favoriteId()))
        }
        assertEquals(TrackLikeSource.YANDEX, trackLikeSource("123:456"))
        assertTrue(isTrackFavorite("123:456") { it == "123:456" })
        assertNull(trackLikeSource("torrent:123"))
        assertNull(trackLikeSource("dz:bad"))
        assertNull(trackLikeSource("local:123"))
        assertNull(FullTrackInfo(id = "local:/track.flac", title = "File").favoriteId())
        assertEquals("123", FullTrackInfo(id = "local:/track.flac", title = "File", realId = "123").favoriteId())
    }

    @Test fun unknownBitrateIsNeverAQualityPreset() {
        assertNull(PlayerUiState().audioLabel())
        assertEquals("YouTube", PlayerUiState(playbackSource = "YouTube").audioLabel())
        val rate = DownloadedAudioWriter.bitrateFromSize(3_200_000, 200_000)
        assertEquals(128, rate)
        assertEquals("YouTube · ≈128 кбит/с", PlayerUiState(bitrate = rate, bitrateEstimated = true, playbackSource = "YouTube").audioLabel())
        assertNull(DownloadedAudioWriter.bitrateFromSize(3_200_000, 0))
    }

    @Test fun manualAndOriginalVersionsDoNotCollide() {
        val index = DownloadedIndex()
        val path = "/HQ/Artist/Artist — Title [42].flac"
        val manual = downloadKey("42", "wuAbpqTPM2I")
        assertNotEquals(manual, downloadKey("42", "wuAbpqTPM2i"))
        assertEquals("42", downloadKey("42:111", null))
        assertEquals("ytm_video", downloadKey("ytm:video", null))
        assertEquals("dz_123", downloadKey("dz:123", null))
        index.add(path)
        assertEquals(path, index.lookup("42", "Alias", "Title", "2"))
        assertNull(index.lookup("43", "Artist", "Title", "2"))
        assertNull(index.lookup(manual, "Artist", "Title", "2"))
        val chosen = "/HQ/Artist/Artist — Title [$manual].m4a"
        index.add(chosen)
        assertEquals(chosen, index.lookup(manual, "Artist", "Title", "2"))
        assertEquals("Song (Live)", titleWithoutDownloadId("Song (Live) [$manual]"))
        assertEquals("Song (Live)", LocalTrackResolver.formatTrackTitle("Song (Live)", "Live"))
    }

    @Test fun legacyAndTorrents() {
        val index = DownloadedIndex()
        val legacy = "/LQ/A/A — Song.mp3"
        index.add(legacy)
        assertEquals(legacy, index.lookup("42", "A", "Song", "1"))
        assertNull(index.lookup("42@aa", "A", "Song", "1"))
        assertNull(index.lookup("42", "A", "Song (Remix)", "1"))
        index.add("/Torrent/A/A — Song [42].flac")
        assertNull(index.lookup("42", "Artist", "Different song", "2"))
    }

    @Test fun folderTestLeavesOnlyTheExistingFile() {
        val root = Files.createTempDirectory("trnx-folder").toFile()
        try {
            val file = root.resolve("old.mp3").apply { writeText("keep") }
            assertTrue(canWriteMusicFolder(root.absolutePath))
            assertFalse(canWriteMusicFolder(file.absolutePath))
            assertFalse(canWriteMusicFolder(root.resolve("missing").absolutePath))
            assertFalse(canWriteMusicFolder(""))
            assertEquals(listOf(file), root.listFiles().orEmpty().toList())
            assertEquals("keep", file.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun downloadErrorsAreRedactedAndTransientErrorsCanBeRetried() {
        val failure = downloadFailure(Exception("HTTP 403 https://example.invalid/?token=test"))
        assertFalse(failure.message.contains("token"))
        assertTrue(downloadFailure(Exception("HTTP 429")).retryable)
        assertFalse(downloadFailure(Exception("HTTP 401")).retryable)
    }
}

package io.github.audiz

import io.github.audiz.api.MusicRepository
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.player.PlaybackManager
import io.github.audiz.player.isPrematureStreamEnd
import io.github.audiz.player.YOUTUBE_BOT_CHECK_ERROR_MESSAGE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackManagerPreloadTest {

    @BeforeTest
    fun setUp() {
        saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, "false")
    }

    @AfterTest
    fun tearDown() {
        saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, "false")
    }

    private fun createDummyTrack(id: String, title: String): FullTrackInfo {
        return FullTrackInfo(
            id = id,
            title = title,
            artists = emptyList(),
            albums = emptyList(),
            durationMs = 180000L
        )
    }

    @Test
    fun testSequentialCandidateResolution() {
        val tracks = listOf(
            createDummyTrack("1", "Track 1"),
            createDummyTrack("2", "Track 2"),
            createDummyTrack("3", "Track 3")
        )

        var currentLoaded = tracks
        val playbackManager = PlaybackManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getMusicStoragePath = { "" },
            getSelectedQuality = { "1" },
            isRecordToDisk = { false },
            isTrackDownloaded = { _, _ -> false },
            getLoadedTracks = { currentLoaded },
            getSearchTracks = { emptyList() }
        )

        val firstCandidate = playbackManager.calculateNextTrackCandidate()
        assertEquals("1", firstCandidate?.id)

    }

    @Test
    fun testWaveModeCandidateResolution() {
        val waveNext = createDummyTrack("wave-next", "Wave Next")
        var isWave = true

        val playbackManager = PlaybackManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getMusicStoragePath = { "" },
            getSelectedQuality = { "1" },
            isRecordToDisk = { false },
            isTrackDownloaded = { _, _ -> false },
            getLoadedTracks = { emptyList() },
            getSearchTracks = { emptyList() },
            isWaveMode = { isWave },
            getNextWaveTrack = { waveNext }
        )

        val candidate = playbackManager.calculateNextTrackCandidate()
        assertEquals("wave-next", candidate?.id)

        isWave = false
        val candidateNonWave = playbackManager.calculateNextTrackCandidate()
        assertNull(candidateNonWave)
    }

    @Test
    fun onlyEarlyStreamEndsWithRecentReadFailureCountAsInterrupted() {
        assertTrue(isPrematureStreamEnd(60_000, 180_000, 19_999))
        assertEquals(false, isPrematureStreamEnd(60_000, 180_000, 20_000))
        assertEquals(false, isPrematureStreamEnd(60_000, 180_000, null))
        assertEquals(false, isPrematureStreamEnd(168_000, 180_000, 100))
        assertEquals(false, isPrematureStreamEnd(0, 15_000, 100))
    }

    @Test
    fun handlePlaybackErrorSkipsRedundantYouTubeDownloadAndReportsBotCheckMessage() = runBlocking {
        val reportedErrors = mutableListOf<String>()
        val ytTrack = createDummyTrack("yt:QQcZ6iRhHC4", "Rhiannon")
        val playbackManager = PlaybackManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getMusicStoragePath = { "" },
            getSelectedQuality = { "2" },
            isRecordToDisk = { false },
            isTrackDownloaded = { _, _ -> false },
            getLoadedTracks = { listOf(ytTrack) },
            getSearchTracks = { emptyList() },
            onError = { reportedErrors.add(it) }
        )

        playbackManager.setInitialTrack(ytTrack)
        playbackManager.recordStreamInitFailure(
            failedTrackId = "yt:QQcZ6iRhHC4",
            errorMessage = "tv_samsung: LOGIN_REQUIRED (Войдите в аккаунт, чтобы подтвердить, что вы не бот)"
        )

        playbackManager.handlePlaybackError("Не удалось загрузить аудиопоток")

        assertEquals(listOf(YOUTUBE_BOT_CHECK_ERROR_MESSAGE), reportedErrors)
    }

    @Test
    fun preloadedStreamDurationIsRememberedForUpcomingTrackWithUnknownMetadataDuration() {
        val currentTrack = createDummyTrack("yt:g1-ml0GsSes", "Kiss from a Rose")
        val nextTrack = createDummyTrack("yt:DW-YcdN6_SU", "My Heart Is Burning").copy(durationMs = 0L)
        val playbackManager = PlaybackManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getMusicStoragePath = { "" },
            getSelectedQuality = { "2" },
            isRecordToDisk = { false },
            isTrackDownloaded = { _, _ -> false },
            getLoadedTracks = { listOf(currentTrack, nextTrack) },
            getSearchTracks = { emptyList() },
        )

        playbackManager.setInitialTrack(currentTrack)
        playbackManager.handleStreamMetaResolved(
            resolvedTrackId = nextTrack.id,
            meta = TrackStreamMeta(
                directUrl = "hls://DW-YcdN6_SU",
                aesKey = ByteArray(0),
                codec = "aac",
                bitrate = 128,
                totalSizeBytes = 3_900_000L,
                loudnessDb = 3.74,
                durationMs = 246_000L,
            ),
        )

        assertEquals(180_000L, playbackManager.durationMs)
        assertEquals(246_000L, playbackManager.resolveKnownDurationMs(nextTrack.id))
    }
}

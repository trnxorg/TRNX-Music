package io.github.audiz.player

import io.github.audiz.AppConfigKeys
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig
import io.github.audiz.api.MusicRepository
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.DownloadedTrackAudio
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlin.coroutines.CoroutineContext
import kotlin.test.*

class PlaybackManagerUpNextTest {
    // Отложенный запуск аудиозадач позволяет проверить маршрутизацию без аудиоустройства и сети.
    private class DeferredDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    private val a = FullTrackInfo(id = "a", title = "A")
    private val b = FullTrackInfo(id = "b", title = "B")
    private val c = FullTrackInfo(id = "c", title = "C")
    private val x = FullTrackInfo(id = "local:/queued.wav", title = "Queued", durationMs = 123456, coverUri = "cover")

    private fun fixture(tracks: List<FullTrackInfo> = listOf(a, b, c), block: CoroutineScope.(PlaybackManager) -> Unit) {
        val previousShuffle = loadAppConfig(AppConfigKeys.PLAYER_SHUFFLE)
        val scope = CoroutineScope(SupervisorJob() + DeferredDispatcher())
        val manager = PlaybackManager(scope, MusicRepository(), getMusicStoragePath = { "" },
            getSelectedQuality = { "1" }, isRecordToDisk = { false }, getLoadedTracks = { tracks })
        try {
            manager.queueManager.isShuffleEnabled = false
            manager.setInitialTrack(a)
            scope.block(manager)
        } finally {
            manager.release()
            scope.cancel()
            saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, previousShuffle.orEmpty())
        }
    }

    @Test
    fun independentNormalizationSettingsSurviveRecreatingThePlayer() {
        val legacy = AppConfigKeys.PLAYER_VOLUME_NORMALIZATION
        val keys = listOf(legacy, AppConfigKeys.PLAYER_YOUTUBE_VOLUME_NORMALIZATION,
            AppConfigKeys.PLAYER_YANDEX_VOLUME_NORMALIZATION)
        val before = keys.associateWith { loadAppConfig(it) }
        try {
            keys.forEach { saveAppConfig(it, "") }
            fixture {
                assertTrue(it.isYouTubeVolumeNormalizationEnabled)
                assertFalse(it.isYandexVolumeNormalizationEnabled)
            }
            saveAppConfig(legacy, "false")
            fixture {
                assertFalse(it.isYouTubeVolumeNormalizationEnabled)
                it.toggleYandexVolumeNormalization(true)
            }
            fixture {
                assertTrue(it.isYandexVolumeNormalizationEnabled)
                assertFalse(it.isYouTubeVolumeNormalizationEnabled)
                it.toggleYouTubeVolumeNormalization(true)
                it.toggleYandexVolumeNormalization(false)
            }
            fixture {
                assertTrue(it.isYouTubeVolumeNormalizationEnabled)
                assertFalse(it.isYandexVolumeNormalizationEnabled)
            }
        } finally {
            before.forEach { (key, value) -> saveAppConfig(key, value.orEmpty()) }
        }
    }

    @Test
    fun slowInitialPreparationDoesNotFinishTrackOrAdvanceQueue() = fixture { manager ->
        manager.onSlowPlaybackStartDetected()

        assertEquals(a.id, manager.trackId)
        assertEquals(b, manager.calculateNextTrackCandidate())
        assertFalse(manager.upNextQueue.state.suspended)
        assertFalse(manager.shouldRecoverUnconfirmedStart(48, fallbackDownloading = false))
        assertFalse(manager.shouldRecoverUnconfirmedStart(240, fallbackDownloading = true))
        assertTrue(manager.shouldRecoverUnconfirmedStart(240, fallbackDownloading = false))
    }

    @Test
    fun explicitPlayStartsPreparedTrackAndDoesNotToggleItToPause() = fixture { manager ->
        manager.pause()
        assertFalse(manager.isPaused)

        manager.play()
        assertTrue(manager.isPlayLoading)
        manager.play()
        assertTrue(manager.isPlayLoading)
        assertFalse(manager.isPaused)
        assertEquals(a.id, manager.trackId)
    }

    @Test
    fun explicitPlayWithoutCurrentTrackStartsPendingQueue() = fixture { manager ->
        manager.stopPlayback()
        manager.addToUpNext(x)

        manager.play()

        assertEquals(x, manager.upNextQueue.state.current?.track)
        assertTrue(manager.upNextQueue.state.pending.isEmpty())
    }

    @Test
    fun queueOverridesPreloadAndReturnsToOriginalNextTrack() = fixture { manager ->
        manager.addToUpNext(x)
        assertEquals(a.id, manager.trackId)
        assertEquals(x, manager.plannedNextTrack)
        manager.playNextTrack()
        assertEquals(x, manager.upNextQueue.state.current?.track)
        assertEquals(b, manager.calculateNextTrackCandidate())
        assertEquals(x, manager.findTrackInfo(x.id))
        manager.setInitialTrack(x)
        manager.playNextTrack()
        assertEquals(b, manager.upNextQueue.state.current?.track)
        assertTrue(manager.upNextQueue.state.pending.isEmpty())
    }

    @Test
    fun clearedPendingQueueStillReturnsToOriginalPlaylist() = fixture { manager ->
        manager.addToUpNext(x)
        manager.addToUpNext(c)
        manager.playNextTrack()
        manager.setInitialTrack(x)
        manager.upNextQueue.clearPending()
        manager.refreshUpNextPreload()
        assertEquals(b, manager.plannedNextTrack)
        manager.playNextTrack()
        assertEquals(b, manager.upNextQueue.state.current?.track)
    }

    @Test
    fun explicitSelectionClearsQueueAndRestartsNormalNavigation() = fixture { manager ->
        manager.addToUpNext(x)
        manager.playNextTrack()
        manager.playTrack(c.id, c.title, "")
        assertEquals(UpNextState(), manager.upNextQueue.state)
    }

    @Test
    fun downloadedRecoveryKeepsFailurePositionInsteadOfRestarting() = fixture { manager ->
        manager.applyDownloadedAudioInfo(
            audio = DownloadedTrackAudio(ByteArray(4096), "mp3", 128),
            forTrackId = "dz:recovery",
            quality = "1",
            startPositionMs = 83_000L,
        )
        assertEquals(83_000L, manager.positionMs)
    }

    @Test
    fun shuffleDoesNotChangeInsertedOrderOrLoseOriginalCycle() = fixture { manager ->
        manager.queueManager.isShuffleEnabled = true
        manager.queueManager.recordPlayedInCycle(a.id)
        manager.queueManager.plannedNextTrack = c
        manager.addToUpNext(x)
        manager.addToUpNext(c)
        assertEquals(x, manager.calculateNextTrackCandidate())
        manager.playNextTrack()
        val resume = manager.upNextQueue.state.resumeTrack
        assertEquals(c, resume)
        assertEquals(c, manager.calculateNextTrackCandidate())
        manager.setInitialTrack(x)
        manager.playNextTrack()
        assertEquals(c, manager.upNextQueue.state.current?.track)
        assertEquals(resume, manager.calculateNextTrackCandidate())
        assertFalse(manager.queueManager.playedInCycleTrackIds.contains(x.id))
        assertTrue(manager.queueManager.playedInCycleTrackIds.contains(a.id))
        manager.queueManager.isShuffleEnabled = false
    }

    @Test
    fun endOfLoadedPageKeepsOriginalAnchorForPagination() = fixture(listOf(a)) { manager ->
        manager.addToUpNext(x)
        manager.playNextTrack()
        assertEquals(a.id, manager.upNextQueue.state.anchorId)
        assertNull(manager.upNextQueue.state.resumeTrack)
        manager.setInitialTrack(x)
        manager.playNextTrack()
        // Догрузка страницы запланирована на диспетчере, а исходный курсор сохранён.
        assertFalse(manager.upNextQueue.state.suspended)
        assertEquals(a.id, manager.upNextQueue.state.anchorId)
    }

    @Test
    fun swipeRejectsTheOldPlanWhenAnotherTrackIsPutNext() = fixture { manager ->
        val original = assertNotNull(manager.planSwipe(previous = false))
        assertEquals(b, original.track)
        manager.addToUpNext(x, first = true)

        assertFalse(manager.commitSwipe(original))
        assertEquals(x, manager.upNextQueue.state.pending.single().track)
        val replacement = assertNotNull(manager.planSwipe(previous = false))
        assertEquals(x, replacement.track)
        assertTrue(manager.commitSwipe(replacement))
        assertEquals(x, manager.upNextQueue.state.current?.track)
    }

    @Test
    fun regularQueueInsertionKeepsAlreadyPlayedTracksInForwardOrder() = fixture { manager ->
        manager.queueManager.recordForward(c.id)
        manager.queueManager.recordForward(b.id)
        manager.addToUpNext(x)

        for (track in listOf(b, c, x)) {
            val plan = assertNotNull(manager.planSwipe(previous = false))
            assertEquals(track, plan.track)
            assertTrue(manager.commitSwipe(plan))
            assertEquals(track, manager.upNextQueue.state.current?.track)
            manager.resetLoadingFlags()
            manager.setInitialTrack(track)
        }
    }

    @Test
    fun swipeBackwardUsesHistoryEvenAfterFiveSeconds() = fixture { manager ->
        manager.setInitialTrack(b)
        manager.queueManager.recordPlayed(a.id)
        manager.queueManager.recordPlayed("removed")
        manager.seekTo(12_000)
        assertEquals(12_000L, manager.positionMs)
        val plan = assertNotNull(manager.planSwipe(previous = true))

        assertEquals(a, plan.track)
        assertTrue(manager.commitSwipe(plan))
        assertEquals(listOf(b.id), manager.forwardHistory.toList())
        assertTrue(manager.isPrevLoading)

        manager.resetLoadingFlags()
        // The swipe already selected A. A late restore of B must not undo the swipe.
        assertEquals(a.id, manager.trackId)
        manager.setInitialTrack(b)
        assertEquals(a.id, manager.trackId)
        coroutineContext.cancelChildren()
        manager.setInitialTrack(a.copy(title = "Restored A"))
        assertEquals(a.id, manager.trackId)
        assertEquals("Restored A", manager.trackTitle)
        val forward = assertNotNull(manager.planSwipe(previous = false))
        assertEquals(b, forward.track)
        assertTrue(manager.commitSwipe(forward))
        assertTrue(manager.forwardHistory.isEmpty())
    }

    @Test
    fun atTheEndOfTheLoadedPagePreviewWaitsForTheNextPage() = fixture(listOf(a)) { manager ->
        val plan = assertNotNull(manager.planSwipe(previous = false))
        assertNull(plan.track)
        assertEquals(NavigationTarget.LoadMoreAfter(0), plan.target)
    }

    @Test
    fun observingShuffleKeepsTheSameCandidateWithoutAdvancingTheCycle() = fixture { manager ->
        manager.queueManager.isShuffleEnabled = true
        val plan = assertNotNull(manager.planSwipe(previous = false))
        assertTrue(plan.track in listOf(b, c))
        repeat(5) {
            assertEquals(plan, manager.planSwipe(previous = false))
            assertEquals(plan.track, manager.calculateNextTrackCandidate())
        }
        assertTrue(manager.queueManager.playedInCycleTrackIds.isEmpty())
        assertTrue(manager.commitSwipe(plan))
        assertTrue(manager.queueManager.playedInCycleTrackIds.contains(a.id))
    }

    @Test
    fun waveTrackEndPlaysUpNextQueueBeforeResumingWave() {
        val w1 = FullTrackInfo(id = "w1", title = "W1")
        val w2 = FullTrackInfo(id = "w2", title = "W2")
        val w3 = FullTrackInfo(id = "w3", title = "W3")
        val waveTracks = listOf(w1, w2, w3)
        var waveIndex = 0
        var waveFinishedCalls = 0
        val reportedFinished = mutableListOf<String?>()
        val playedWaveIndexes = mutableListOf<Int>()
        val previousShuffle = loadAppConfig(AppConfigKeys.PLAYER_SHUFFLE)
        val scope = CoroutineScope(SupervisorJob() + DeferredDispatcher())
        val manager = PlaybackManager(scope, MusicRepository(), getMusicStoragePath = { "" },
            getSelectedQuality = { "1" }, isRecordToDisk = { false }, getLoadedTracks = { emptyList() },
            isWaveMode = { true },
            onPlayWaveByIndex = { index, _ -> playedWaveIndexes += index; waveIndex = index },
            onWaveTrackFinished = { waveFinishedCalls++ },
            getWaveTracks = { waveTracks },
            getWaveCurrentIndex = { waveIndex },
            getNextWaveTrack = { waveTracks.getOrNull(waveIndex + 1) },
            onWaveTrackFinishedReported = { reportedFinished += it })
        try {
            manager.queueManager.isShuffleEnabled = false
            manager.setInitialTrack(w1)
            manager.addToUpNext(x)
            manager.addToUpNext(c)

            // Конец трека Волны: следующим играет очередь, Волна не переключается.
            manager.advanceAfterTrackEnd(w1.id, 0L)
            assertEquals(x, manager.upNextQueue.state.current?.track)
            assertEquals(listOf<String?>(w1.id), reportedFinished)

            manager.setInitialTrack(x)
            manager.advanceAfterTrackEnd(x.id, 0L)
            assertEquals(c, manager.upNextQueue.state.current?.track)

            // Очередь исчерпана: возвращаемся ровно к следующему треку Волны.
            manager.setInitialTrack(c)
            manager.advanceAfterTrackEnd(c.id, 0L)
            assertEquals(listOf(1), playedWaveIndexes)
            assertEquals(0, waveFinishedCalls)
            // Треки очереди не учитываются как прослушивания Волны.
            assertEquals(listOf<String?>(w1.id), reportedFinished)
        } finally {
            manager.release()
            scope.cancel()
            saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, previousShuffle.orEmpty())
        }
    }

    @Test
    fun swipeUpdatesFavoriteTargetAndArtworkTogetherBeforeAudioIsReady() {
        val song = b.copy(id = "ytm:abCDEfG1245", coverUri = "cover-b", durationMs = 123456L)
        fixture(listOf(a, song, c)) { manager ->
            assertTrue(manager.commitSwipe(assertNotNull(manager.planSwipe(previous = false))))
            assertEquals(song.id, manager.trackId)
            assertEquals(song.coverUri, manager.coverUri)
            assertEquals(123456L, manager.durationMs)
            assertTrue(manager.commitSwipe(assertNotNull(manager.planSwipe(previous = false))))
            assertEquals(c.id, manager.trackId)
            assertNull(manager.coverUri)
            assertEquals(0L, manager.durationMs)
        }
    }

    @Test
    fun rapidConsecutiveSwipesAdvanceWithoutWaitingForPreviousLoad() = fixture { manager ->
        val first = assertNotNull(manager.planSwipe(previous = false))
        assertEquals(b, first.track)
        assertTrue(manager.commitSwipe(first))
        assertEquals(b.id, manager.trackId)
        assertTrue(manager.isNextLoading)

        val second = assertNotNull(manager.planSwipe(previous = false))
        assertEquals(c, second.track)
        assertTrue(manager.commitSwipe(second))
        assertEquals(c.id, manager.trackId)
    }

    @Test
    fun waveSwipeStillCommitsWhenWaveTailRefreshesMidSlide() {
        val w1 = FullTrackInfo(id = "w1", title = "W1")
        val w2 = FullTrackInfo(id = "w2", title = "W2")
        val wRefreshed = FullTrackInfo(id = "w3", title = "W3")
        var nextCandidate = w2
        var nextWaveCalls = 0
        val previousShuffle = loadAppConfig(AppConfigKeys.PLAYER_SHUFFLE)
        val scope = CoroutineScope(SupervisorJob() + DeferredDispatcher())
        val manager = PlaybackManager(
            scope, MusicRepository(), getMusicStoragePath = { "" },
            getSelectedQuality = { "1" }, isRecordToDisk = { false }, getLoadedTracks = { emptyList() },
            isWaveMode = { true },
            onPlayNextWave = { nextWaveCalls++ },
            getWaveTracks = { listOf(w1, nextCandidate) },
            getWaveCurrentIndex = { 0 },
            getNextWaveTrack = { nextCandidate },
        )
        try {
            manager.queueManager.isShuffleEnabled = false
            manager.setInitialTrack(w1)

            val plan = assertNotNull(manager.planSwipe(previous = false))
            assertEquals(w2, plan.track)

            nextCandidate = wRefreshed
            assertTrue(manager.commitSwipe(plan))
            assertEquals(1, nextWaveCalls)
        } finally {
            manager.release()
            scope.cancel()
            saveAppConfig(AppConfigKeys.PLAYER_SHUFFLE, previousShuffle.orEmpty())
        }
    }
}

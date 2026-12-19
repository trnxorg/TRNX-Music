package io.github.audiz

import io.github.audiz.api.MusicRepository
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.NavigationTarget
import io.github.audiz.player.PlaybackNavigator
import io.github.audiz.player.PlaybackQueueManager
import io.github.audiz.player.PlaybackQueueSource
import io.github.audiz.player.UpNextQueue
import io.github.audiz.wave.WaveManager
import io.github.audiz.wave.OurWaveEngine
import io.github.audiz.wave.OurWaveSeeds
import io.github.audiz.models.LastPlaybackSession
import io.github.audiz.models.LastPlaybackType
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WaveManagerTest {

    private fun createDummyTrack(id: String, title: String) = FullTrackInfo(
        id = id,
        title = title,
        durationMs = 180000L,
        artists = listOf(FullArtistInfo(id = 1, name = "Artist"))
    )

    private fun CoroutineScope.ourWave(files: suspend () -> List<FullTrackInfo>): WaveManager = WaveManager(
        scope = this,
        repository = MusicRepository(),
        getAccessToken = { "" },
        ourWaveEngineProvider = {
            OurWaveEngine(
                getLikes = { emptyList() }, getHistory = { emptyList() }, getArtistScores = { _, _ -> emptyMap() },
                radio = { throw AssertionError("Unexpected network request") }, getDownloadedTracks = files,
                isTrackDisliked = { false }, shouldSkipTrack = { false }, isRecentRepeat = { false },
                nowMs = { 0L },
            )
        },
    )

    @Test
    fun restoringOurWaveDoesNotStartRadioOrScanDisk() = runBlocking {
        val manager = ourWave { throw AssertionError("Unexpected scan") }
        val song = createDummyTrack("local:/Music/a.flac", "On disk")
        manager.restoreSession(LastPlaybackSession(
            type = LastPlaybackType.WAVE, waveTitle = "Офлайн",
            waveSeeds = listOf(OurWaveSeeds.OFFLINE), lastTrackId = song.id, lastTrackInfo = song,
        ))
        manager.loadInitialWave(autoPlay = false)
        assertTrue(manager.isOurWaveActive)
        assertEquals(song, manager.currentWaveTrack)
        assertFalse(manager.isWaveLoading)
    }

    @Test
    fun restoringDisabledAiKeepsCurrentTrackWithoutResumingThePrompt() = runBlocking {
        val manager = ourWave { throw AssertionError("Unexpected scan") }
        val song = createDummyTrack("ytm:0123456789a", "Online")
        manager.restoreSession(LastPlaybackSession(
            type = LastPlaybackType.WAVE, waveTitle = "Disco",
            waveSeeds = listOf(OurWaveSeeds.aiSeed("42")), lastTrackId = song.id, lastTrackInfo = song,
        ))
        manager.startAiPromptWave("Disco")
        assertNull(manager.activeAiWaveContext)
        assertEquals(listOf(OurWaveSeeds.PERSONAL), manager.currentWaveSeeds)
        assertEquals(song, manager.currentWaveTrack)
        assertFalse(manager.isWaveLoading)
    }

    @Test
    fun offlinePrefetchKeepsThePlayingSourceUntilTransition() = runBlocking {
        val online = createDummyTrack("ytm:0123456789a", "Online")
        val offline = createDummyTrack("local:/Music/B.flac", "On disk")
        val manager = coroutineScope {
            ourWave { listOf(offline) }.also {
                it.restoreSession(LastPlaybackSession(
                    type = LastPlaybackType.WAVE, waveTitle = "Для меня",
                    waveSeeds = listOf(OurWaveSeeds.PERSONAL), lastTrackId = online.id, lastTrackInfo = online,
                ))
                it.playWaveTrack(0)
            }
        }
        assertEquals(listOf(online.id, offline.id), manager.waveTracks.map { it.id })
        assertFalse(manager.isWaveFallback)
        manager.playWaveTrackDirect(offline)
        assertTrue(manager.isWaveFallback)
        manager.playWaveTrackDirect(online)
        assertFalse(manager.isWaveFallback)
    }

    @Test
    fun emptyOfflineLibraryDoesNotReplaceCurrentWaveOrItsThemes() = runBlocking {
        val song = createDummyTrack("102", "Playing")
        val manager = coroutineScope {
            ourWave { emptyList() }.also {
                it.installInitialTracks(listOf(song))
                it.startThematicWave("Офлайн", listOf(OurWaveSeeds.OFFLINE))
            }
        }
        assertFalse(manager.isOurWaveActive)
        assertEquals(song, manager.currentWaveTrack)
        assertTrue(manager.recentThematicWaves.none { OurWaveSeeds.isOurWaveSeeds(it.seeds) })
    }

    @Test
    fun explicitOfflineSelectionWorksWithoutYandexSession() = runBlocking {
        val song = createDummyTrack("local:/Music/track.flac", "On disk")
        var count = 0
        val manager = coroutineScope {
            ourWave { count++; listOf(song) }.also {
                it.loadInitialWave(autoPlay = true)
                assertEquals(0, count)
                it.startThematicWave("Офлайн", listOf(OurWaveSeeds.OFFLINE))
            }
        }
        assertEquals(1, count)
        assertEquals(song, manager.currentWaveTrack)
        assertTrue(manager.isOurWaveActive)
        assertTrue(manager.recentThematicWaves.none { OurWaveSeeds.isOurWaveSeeds(it.seeds) })
    }

    @Test
    fun failedWaveTrackAdvancesWithoutReportingACompletedPlay() {
        val wave = WaveManager(CoroutineScope(Dispatchers.Unconfined), MusicRepository(), { "" })
        val list = (1..7).map { createDummyTrack("$it", "Track $it") }
        wave.installInitialTracks(list)
        wave.playWaveTrack(0)
        wave.onWaveTrackFailed(0L)
        assertEquals(list[1], wave.currentWaveTrack)
        assertTrue(wave.getWavePlaybackHistory().isEmpty())
    }

    @Test
    fun waveFinishesAReplayedTrackBeforeReturningToHistoryAndFilteringRecommendations() {
        val played = (1..8).map(Int::toString).toMutableSet()
        val wave = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
            isRecentRepeat = { it.id in played },
        )
        wave.installInitialTracks((1..10).map { createDummyTrack(it.toString(), "Track $it") })
        wave.playWaveTrack(0)

        assertEquals("9", wave.getNextWaveTrackCandidate()?.id)
        wave.playNextWaveTrack()
        assertEquals("9", wave.currentWaveTrack?.id)
        played.add("9")
        wave.playPrevWaveTrack()
        assertEquals("1", wave.currentWaveTrack?.id)

        assertEquals("9", wave.getNextWaveTrackCandidate()?.id)
        wave.onWaveTrackFinished()
        assertEquals("9", wave.currentWaveTrack?.id)
        wave.onWaveTrackFinished()
        assertEquals("10", wave.currentWaveTrack?.id)
    }

    @Test
    fun nextAfterPreviousReturnsToTheAlreadyPlayedTrack() {
        val played = mutableSetOf("1", "3")
        val wave = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
            isRecentRepeat = { it.id in played },
        )
        wave.installInitialTracks((1..4).map { createDummyTrack(it.toString(), "Track $it") })
        wave.playWaveTrack(0)
        wave.playNextWaveTrack()
        assertEquals("2", wave.currentWaveTrack?.id)
        played.add("2")

        wave.playPrevWaveTrack()
        assertEquals("1", wave.currentWaveTrack?.id)
        assertEquals("2", wave.getNextWaveTrackCandidate()?.id)
        wave.playNextWaveTrack()
        assertEquals("2", wave.currentWaveTrack?.id)

        wave.playNextWaveTrack()
        assertEquals("4", wave.currentWaveTrack?.id)
    }

    @Test
    fun wavePreviewRespectsForwardHistoryAndAnExplicitNextTrack() {
        val tracks = (1..10).map { createDummyTrack(it.toString(), "Track $it") }
        val wave = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
        )
        wave.installInitialTracks(tracks)
        wave.playWaveTrack(0)
        wave.playNextWaveTrack()
        wave.playPrevWaveTrack()

        val queue = UpNextQueue()
        val navigator = PlaybackNavigator(queue, PlaybackQueueManager(), object : PlaybackQueueSource {
            override fun getLoadedTracks() = tracks
        }, wave) { id -> tracks.firstOrNull { it.id == id } }
        val regular = createDummyTrack("regular", "Regular queue item")
        val urgent = createDummyTrack("urgent", "Play next")
        queue.add(regular)
        assertEquals(NavigationTarget.Wave(tracks[1]), navigator.planNext("1"))
        assertEquals(NavigationTarget.Wave(tracks[1]), navigator.resolveNext("1"))
        assertEquals(listOf(regular), queue.state.pending.map { it.track })

        queue.add(urgent, first = true)
        assertEquals(NavigationTarget.UpNext(urgent), navigator.planNext("1"))
        assertEquals(NavigationTarget.UpNext(urgent), navigator.resolveNext("1"))
        queue.clearPending()
        assertEquals(NavigationTarget.UpNext(tracks[1]), navigator.planNext("urgent"))
    }

    @Test
    fun waveDoesNotFallBackToRepeatsWhenEntireBufferWasPlayed() {
        val wave = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
            shouldSkipRecommendedTrack = { true },
            isRecentRepeat = { true },
        )
        wave.installInitialTracks(listOf(createDummyTrack("1", "First"), createDummyTrack("2", "Second")))
        wave.playWaveTrack(0)

        assertNull(wave.getNextWaveTrackCandidate())
        wave.onWaveTrackFinished()
        assertEquals("1", wave.currentWaveTrack?.id)
    }

    @Test
    fun testInitialState() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        assertFalse(waveManager.isWaveMode)
        assertFalse(waveManager.isWaveLoading)
        assertNull(waveManager.currentWaveTrack)
        assertEquals(0, waveManager.waveTracks.size)
        assertEquals(0, waveManager.wavePastTracks.size)
        assertEquals(0, waveManager.waveFutureTracks.size)
    }

    @Test
    fun testCurrentWaveTrackResolution() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        val track1 = createDummyTrack("1", "Song 1")
        val track2 = createDummyTrack("2", "Song 2")

        waveManager.waveTracks.addAll(listOf(track1, track2))

        assertEquals(track1.id, waveManager.currentWaveTrack?.id)

        waveManager.resetWaveMode()
        assertFalse(waveManager.isWaveMode)
    }

    @Test
    fun testResetWaveMode() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        waveManager.resetWaveMode()
        assertFalse(waveManager.isWaveMode)
    }

    @Test
    fun testInstantSkipToNextTrackInQueue() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        val track1 = createDummyTrack("1", "Song 1")
        val track2 = createDummyTrack("2", "Song 2")
        val track3 = createDummyTrack("3", "Song 3")

        waveManager.waveTracks.addAll(listOf(track1, track2, track3))
        waveManager.playWaveTrack(0)

        assertEquals("1", waveManager.currentWaveTrack?.id)
        assertEquals(0, waveManager.waveCurrentIndex)

        waveManager.playNextWaveTrack()

        assertEquals(1, waveManager.waveCurrentIndex)
        assertEquals("2", waveManager.currentWaveTrack?.id)
        assertEquals(1, waveManager.wavePastTracks.size)
        assertEquals("1", waveManager.wavePastTracks.first().id)

        waveManager.playNextWaveTrack()

        assertEquals(2, waveManager.waveCurrentIndex)
        assertEquals("3", waveManager.currentWaveTrack?.id)
        assertEquals(2, waveManager.wavePastTracks.size)
        assertEquals("2", waveManager.wavePastTracks.last().id)
    }

    @Test
    fun testNaturalCompletionAdvancesIndex() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        val track1 = createDummyTrack("1", "Song 1")
        val track2 = createDummyTrack("2", "Song 2")

        waveManager.waveTracks.addAll(listOf(track1, track2))
        waveManager.playWaveTrack(0)

        assertEquals("1", waveManager.currentWaveTrack?.id)
        assertEquals(0, waveManager.waveCurrentIndex)

        waveManager.onWaveTrackFinished()

        assertEquals(1, waveManager.waveCurrentIndex)
        assertEquals("2", waveManager.currentWaveTrack?.id)
        assertEquals(1, waveManager.wavePastTracks.size)
        assertEquals("1", waveManager.wavePastTracks.first().id)
    }

    @Test
    fun testGetNextWaveTrackCandidate() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        val track1 = createDummyTrack("1", "Song 1")
        val track2 = createDummyTrack("2", "Song 2")
        val track3 = createDummyTrack("3", "Song 3")

        waveManager.waveTracks.addAll(listOf(track1, track2, track3))
        waveManager.playWaveTrack(0)

        val candidate1 = waveManager.getNextWaveTrackCandidate()
        assertEquals("2", candidate1?.id)

        // If waveFutureTracks is populated (user pressed Prev)
        waveManager.waveFutureTracks.add(track3)
        val candidateFuture = waveManager.getNextWaveTrackCandidate()
        assertEquals("3", candidateFuture?.id)
        waveManager.waveFutureTracks.clear()

        waveManager.playWaveTrack(2)
        val candidateEnd = waveManager.getNextWaveTrackCandidate()
        assertEquals(null, candidateEnd)
    }

    @Test
    fun testThematicWaveAndReset() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        assertNull(waveManager.currentWaveTitle)
        assertTrue(waveManager.currentWaveSeeds.isEmpty())

        waveManager.startThematicWave("Метал", listOf("genre:metal"))
        assertEquals("Метал", waveManager.currentWaveTitle)
        assertEquals(listOf("genre:metal"), waveManager.currentWaveSeeds)

        waveManager.resetToDefaultWave(autoPlay = false)
        assertNull(waveManager.currentWaveTitle)
        assertTrue(waveManager.currentWaveSeeds.isEmpty())
    }

    @Test
    fun testNoDuplicateOrPreviousTrackAfterSkip() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        val track1 = createDummyTrack("1", "Song 1")
        val track2 = createDummyTrack("2", "Song 2")

        waveManager.waveTracks.addAll(listOf(track1, track2))
        waveManager.playWaveTrack(0)

        assertEquals("1", waveManager.currentWaveTrack?.id)

        waveManager.playNextWaveTrack()
        assertEquals("2", waveManager.currentWaveTrack?.id)
        assertEquals(1, waveManager.wavePastTracks.size)
        assertEquals("1", waveManager.wavePastTracks.first().id)

        val nextCandidate = waveManager.getNextWaveTrackCandidate()
        assertFalse(nextCandidate?.id == "1")
        assertFalse(nextCandidate?.id == "2")
    }

    @Test
    fun testRecentThematicWavesManagement() {
        val waveManager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )

        waveManager.recentThematicWaves.clear()

        assertEquals(3, waveManager.defaultThematicWaves.size)
        assertEquals(3, waveManager.defaultThematicWaves.map { it.title }.distinct().size)
        assertTrue(waveManager.defaultThematicWaves.all { preset ->
            WaveManager.ALL_STYLE_PRESETS.any { it.title == preset.title && it.seeds == preset.seeds }
        })

        waveManager.refreshDefaultThematicWaves()
        assertEquals(3, waveManager.defaultThematicWaves.size)
        assertEquals(3, waveManager.defaultThematicWaves.map { it.title }.distinct().size)

        // 2. Start 4 different thematic waves to check FIFO limit of 3
        waveManager.startThematicWave("Поп", listOf("genre:pop"))
        waveManager.startThematicWave("Джаз", listOf("genre:jazz"))
        waveManager.startThematicWave("Метал", listOf("genre:metal"))

        assertEquals(3, waveManager.recentThematicWaves.size)
        assertEquals("Метал", waveManager.recentThematicWaves[0].title)
        assertEquals("Джаз", waveManager.recentThematicWaves[1].title)
        assertEquals("Поп", waveManager.recentThematicWaves[2].title)

        // Add 4th - should push out "Поп"
        waveManager.startThematicWave("Классика", listOf("genre:classical"))
        assertEquals(3, waveManager.recentThematicWaves.size)
        assertEquals("Классика", waveManager.recentThematicWaves[0].title)
        assertEquals("Метал", waveManager.recentThematicWaves[1].title)
        assertEquals("Джаз", waveManager.recentThematicWaves[2].title)

        // Duplicate start should move to top without duplicating
        waveManager.startThematicWave("Метал", listOf("genre:metal"))
        assertEquals(3, waveManager.recentThematicWaves.size)
        assertEquals("Метал", waveManager.recentThematicWaves[0].title)
        assertEquals("Классика", waveManager.recentThematicWaves[1].title)
        assertEquals("Джаз", waveManager.recentThematicWaves[2].title)
    }

    @Test
    fun testSerializationAndAppConfigPersistence() {
        val original = loadAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES)
        val list = listOf(
            io.github.audiz.models.ThematicWavePreset("Поп-рок", listOf("genre:pop-rock")),
            io.github.audiz.models.ThematicWavePreset("Метал", listOf("genre:metal"))
        )
        val json = Json.encodeToString(list)
        try {
            saveAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES, json)
            val loaded = loadAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES)
            assertEquals(json, loaded)
            val decoded = Json { ignoreUnknownKeys = true }
                .decodeFromString<List<io.github.audiz.models.ThematicWavePreset>>(loaded!!)
            assertEquals(list, decoded)
        } finally {
            saveAppConfig(AppConfigKeys.RECENT_THEMATIC_WAVES, original ?: "")
        }
    }

    @Test
    fun testWaveStylePersistenceAcrossRestarts() {
        val originalStyle = loadAppConfig(AppConfigKeys.LAST_WAVE_STYLE)
        try {
            val popRockPreset = WaveManager.ALL_STYLE_PRESETS.firstOrNull { it.title == "Поп-рок" }
            assertNotNull(popRockPreset)
            assertEquals(listOf("genre:pop-rock"), popRockPreset.seeds)

            val manager1 = WaveManager(
                scope = CoroutineScope(Dispatchers.Unconfined),
                repository = MusicRepository(),
                getAccessToken = { "" }
            )

            manager1.startThematicWave("Поп-рок", listOf("genre:pop-rock"))
            assertEquals("Поп-рок", manager1.currentWaveTitle)
            assertEquals(listOf("genre:pop-rock"), manager1.currentWaveSeeds)

            val saved = manager1.loadSavedWaveStyle()
            assertNotNull(saved)
            assertEquals("Поп-рок", saved.title)
            assertEquals(listOf("genre:pop-rock"), saved.seeds)

            // 2. Имитируем перезапуск приложения: создаем новый менеджер
            val manager2 = WaveManager(
                scope = CoroutineScope(Dispatchers.Unconfined),
                repository = MusicRepository(),
                getAccessToken = { "" }
            )
            assertNull(manager2.currentWaveTitle)
            assertFalse(manager2.isWaveMode)

            val restored = manager2.restoreWaveStyleFromConfig()
            assertNotNull(restored)
            assertEquals("Поп-рок", manager2.currentWaveTitle)
            assertEquals(listOf("genre:pop-rock"), manager2.currentWaveSeeds)
            assertTrue(manager2.isWaveMode)

            manager2.resetToDefaultWave(autoPlay = false)
            assertNull(manager2.currentWaveTitle)
            assertTrue(manager2.currentWaveSeeds.isEmpty())
            assertNull(manager2.loadSavedWaveStyle())
        } finally {
            saveAppConfig(AppConfigKeys.LAST_WAVE_STYLE, originalStyle ?: "")
        }
    }

    @Test
    fun testStructuredCategoriesAndDiverseQuickWaveChips() {
        val manager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" }
        )
        manager.recentThematicWaves.clear()

        assertEquals(listOf("diversity", "mood", "language", "genre"), manager.waveCategories.map { it.id })
        assertTrue(manager.waveCategories.all { it.items.isNotEmpty() })

        val artistWave = io.github.audiz.models.WaveThemeOption(
            id = "artist:42",
            title = "Любимый артист",
            seeds = listOf("artist:42"),
            categoryId = "artist",
            isPersonal = true
        )
        val chips = manager.buildQuickWaveChips(artistWaves = listOf(artistWave), limit = 4)
        assertEquals(4, chips.size)
        assertEquals(4, chips.map { it.seeds }.distinct().size)
        assertTrue(chips.any { it.seeds == listOf("diversity:discover") })
        assertTrue(chips.any { it.seeds == listOf("artist:42") })
    }

    @Test
    fun testRemoveTrackFromQueueStaysInWaveModeAndAdvancesPastRecentRepeat() {
        val recentIds = setOf("yt:recent_carnival")
        val manager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
            isRecentRepeat = { it.id in recentIds },
        )
        manager.installInitialTracks(
            listOf(
                FullTrackInfo(id = "yt:old0", title = "Old Track"),
                FullTrackInfo(id = "yt:current", title = "Can't Escape"),
                FullTrackInfo(id = "yt:recent_carnival", title = "Carnival"),
                FullTrackInfo(id = "yt:fresh_next", title = "Fresh Next"),
            )
        )
        manager.playWaveTrack(1)

        manager.removeTrackFromQueue("yt:current", playNextIfCurrent = true)

        assertTrue(manager.isWaveMode)
        assertEquals(listOf("yt:old0", "yt:recent_carnival", "yt:fresh_next"), manager.waveTracks.map { it.id })
        assertEquals(2, manager.waveCurrentIndex)
        assertEquals("yt:fresh_next", manager.currentWaveTrack?.id)
    }

    @Test
    fun testOnTrackIdResolvedBindsRealIdForHighlightingAndMatching() {
        val manager = WaveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getAccessToken = { "" },
        )
        val deezerTrack = FullTrackInfo(id = "dz:987654", title = "Fade to Grey")
        manager.installInitialTracks(listOf(deezerTrack))
        manager.playWaveTrack(0)

        manager.onTrackIdResolved("dz:987654", "12345678")

        val updated = manager.waveTracks.first()
        assertEquals("dz:987654", updated.id)
        assertEquals("12345678", updated.realId)
        assertTrue(io.github.audiz.player.PlaybackQueueManager.isSameTrack(updated, "12345678"))
        assertTrue(io.github.audiz.player.PlaybackQueueManager.isSameTrack(manager.currentWaveTrack!!, "12345678"))
    }
}


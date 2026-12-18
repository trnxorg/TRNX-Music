package io.github.audiz.wave

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OurWaveEngineTest {

    @Test
    fun seedsAndModesParseCleanly() {
        assertTrue(OurWaveSeeds.isOurWaveSeeds(listOf(OurWaveSeeds.PERSONAL)))
        assertEquals(OurWaveMode.DISCOVER, OurWaveSeeds.modeForSeeds(listOf(OurWaveSeeds.DISCOVER)))
        assertEquals(OurWaveMode.OFFLINE, OurWaveSeeds.modeForSeeds(listOf(OurWaveSeeds.OFFLINE)))
        val anchorSeed = OurWaveSeeds.trackSeed("local:/music/song.m4a")
        assertEquals(OurWaveMode.TRACK, OurWaveSeeds.modeForSeeds(listOf(anchorSeed)))
        assertEquals("local:/music/song.m4a", OurWaveSeeds.extractAnchorTrackId(listOf(anchorSeed)))
    }

    @Test
    fun tasteProfileAndRankerAvoidArtistClusteringAndRespectDiscoverMode() {
        val now = 1_765_000_000_000L
        val likes = listOf(
            LikedTrackEntry(
                key = "favorite band::loved track",
                artist = "Favorite Band",
                title = "Loved Track",
                genre = "synthwave",
                sourceIds = mapOf("ym" to "101"),
                likedAt = now - 86_400_000L,
            ),
            LikedTrackEntry(
                key = "indie duo::sunlight",
                artist = "Indie Duo",
                title = "Sunlight",
                genre = "indie",
                sourceIds = mapOf("yt" to "vid_indie"),
                likedAt = now - 5 * 86_400_000L,
            ),
        )
        val profile = OurWaveRanker.buildTasteProfile(
            likes = likes,
            implicitArtistScores = mapOf("favorite band" to 1.0f, "skipped band" to -2.0f),
            nowMs = now,
        )
        assertTrue((profile.artistWeights["favorite band"] ?: 0f) > (profile.artistWeights["skipped band"] ?: 0f))

        val candidates = listOf(
            FullTrackInfo(id = "101", title = "Loved Track", artists = listOf(FullArtistInfo(1L, "Favorite Band"))),
            FullTrackInfo(id = "yt:fb1", title = "Fresh Synth 1", artists = listOf(FullArtistInfo(0L, "Favorite Band"))),
            FullTrackInfo(id = "yt:fb2", title = "Fresh Synth 2", artists = listOf(FullArtistInfo(0L, "Favorite Band"))),
            FullTrackInfo(id = "yt:fb3", title = "Fresh Synth 3", artists = listOf(FullArtistInfo(0L, "Favorite Band"))),
            FullTrackInfo(id = "yt:id1", title = "Moonlight", artists = listOf(FullArtistInfo(0L, "Indie Duo"))),
            FullTrackInfo(id = "yt:new1", title = "Stranger", artists = listOf(FullArtistInfo(0L, "Newcomer"))),
        )

        val discoverRanked = OurWaveRanker.rankAndDiversify(
            candidates = candidates,
            profile = profile,
            mode = OurWaveMode.DISCOVER,
            limit = 6,
            random = Random(42),
        )
        // В режиме «Открытия» уже лайкнутый трек ("101") опускается в конец списка.
        assertEquals("101", discoverRanked.last().id)
        // Артист Favorite Band не должен идти 3 раза подряд при наличии других кандидатов.
        val firstTwoArtists = discoverRanked.take(2).map { it.artists.first().name }
        assertNotEquals(listOf("Favorite Band", "Favorite Band"), firstTwoArtists)
    }

    @Test
    fun selectsDiverseArtistsAsSeedTracks() {
        val now = 1_765_000_000_000L
        val likes = listOf(
            LikedTrackEntry(key = "a::1", artist = "Alpha", title = "Song 1", likedAt = now),
            LikedTrackEntry(key = "a::2", artist = "Alpha", title = "Song 2", likedAt = now - 1000L),
            LikedTrackEntry(key = "b::1", artist = "Beta", title = "Song 3", likedAt = now - 2000L),
            LikedTrackEntry(key = "c::1", artist = "Gamma", title = "Song 4", likedAt = now - 3000L),
        )
        val seeds = OurWaveRanker.selectDiverseSeeds(likes, emptyList(), maxSeeds = 3, nowMs = now, random = Random(1))
        assertEquals(3, seeds.size)
        assertEquals(3, seeds.map { it.artists.first().name }.distinct().size)

        // Проверка на большом списке (>32 элементов для активации TimSort) без нарушения контракта компаратора.
        val largeLikes = (1..250).map { i ->
            LikedTrackEntry(
                key = "artist $i::song $i",
                artist = "Artist $i",
                title = "Song $i",
                likedAt = now - i * 60_000L,
            )
        }
        val largeSeeds = OurWaveRanker.selectDiverseSeeds(largeLikes, emptyList(), maxSeeds = 3, nowMs = now, random = Random(7))
        assertEquals(3, largeSeeds.size)
        assertEquals(3, largeSeeds.map { it.artists.first().name }.distinct().size)
    }

    private fun sampleTrack(id: String, artist: String, title: String, genre: String? = null, year: Int? = null) = FullTrackInfo(
        id = id,
        title = title,
        artists = listOf(FullArtistInfo(0L, artist)),
        albums = if (genre != null || year != null) listOf(FullAlbumInfo(id = 0L, title = "", year = year, genre = genre)) else emptyList(),
    )

    @Test
    fun discoverEnforcesOneTrackPerArtistEvenForHeavilyLikedFavorites() {
        val now = 1_765_000_000_000L
        val likes = (1..20).map { i ->
            LikedTrackEntry(key = "fav::old $i", artist = "Fav Band", title = "Old $i", likedAt = now - i * 1000L)
        }
        val profile = OurWaveRanker.buildTasteProfile(likes, mapOf("skipped band" to -2.5f), now)
        val candidates = buildList {
            repeat(6) { i -> add(sampleTrack("yt:fav$i", "Fav Band", "Fav Track $i")) }
            repeat(12) { i -> add(sampleTrack("yt:new$i", "Fresh Artist $i", "Fresh Track $i")) }
            add(sampleTrack("yt:skip1", "Skipped Band", "Skip Track"))
        }

        val ranked = OurWaveRanker.rankAndDiversify(
            candidates = candidates,
            profile = profile,
            mode = OurWaveMode.DISCOVER,
            limit = 12,
            random = Random(42),
        )

        assertEquals(12, ranked.size)
        val artistCounts = ranked.groupingBy { it.artists.first().name }.eachCount()
        assertTrue(artistCounts.values.all { it <= 1 }, "В Открытиях не должно быть больше 1 трека одного артиста: $artistCounts")
        assertTrue(ranked.take(8).none { it.artists.first().name == "Skipped Band" })
    }

    @Test
    fun personalCapsArtistToTwoTracksWithSpacing() {
        val now = 1_765_000_000_000L
        val likes = (1..15).map { i ->
            LikedTrackEntry(key = "fav::old $i", artist = "Fav Band", title = "Old $i", likedAt = now)
        }
        val profile = OurWaveRanker.buildTasteProfile(likes, emptyMap(), now)
        val candidates = buildList {
            repeat(6) { i -> add(sampleTrack("yt:fav$i", "Fav Band", "Fav Track $i")) }
            repeat(10) { i -> add(sampleTrack("yt:other$i", "Other $i", "Song $i")) }
        }

        val ranked = OurWaveRanker.rankAndDiversify(
            candidates = candidates,
            profile = profile,
            mode = OurWaveMode.PERSONAL,
            limit = 12,
            random = Random(9),
        )

        val favIndices = ranked.mapIndexedNotNull { idx, t -> idx.takeIf { t.artists.first().name == "Fav Band" } }
        assertTrue(favIndices.size <= 2, "Не больше 2 треков одного артиста в батче: $favIndices")
        if (favIndices.size == 2) {
            assertTrue(favIndices[1] - favIndices[0] >= 6, "Между повторами артиста должно быть >= 6 треков: $favIndices")
        }
    }

    @Test
    fun listenClassificationUsesDurationAwareMinuteThreshold() {
        // Обычный трек 3:30 (210 сек): скип на 55-й секунде -> не попал в настроение
        assertEquals(
            TrackListenVerdict.SKIP_NOT_IN_MOOD,
            classifyTrackListen(listenedMs = 55_000L, durationMs = 210_000L, completed = false),
        )
        // Прослушано 1:35 (45%) -> нейтрально
        assertEquals(
            TrackListenVerdict.NEUTRAL,
            classifyTrackListen(listenedMs = 95_000L, durationMs = 210_000L, completed = false),
        )
        // Прослушано 2:25 (69%) -> позитивный вайб
        assertEquals(
            TrackListenVerdict.POSITIVE_VIBE,
            classifyTrackListen(listenedMs = 145_000L, durationMs = 210_000L, completed = false),
        )
        // Короткий трек 1:30 (90 сек): скип на 50-й секунде (55%) -> нейтрально, а не ранний скип
        assertEquals(
            TrackListenVerdict.NEUTRAL,
            classifyTrackListen(listenedMs = 50_000L, durationMs = 90_000L, completed = false),
        )
    }

    @Test
    fun sessionMoodHasInertiaOnStrongVibeAndDecaysOldInfluencesSmoothly() {
        val mood = OurWaveSessionMood()
        val oldSynth = sampleTrack("yt:a1", "Synth Artist", "Night Drive")
        val skip1 = sampleTrack("yt:b1", "Rock Artist 1", "Riff 1")
        val skip2 = sampleTrack("yt:b2", "Rock Artist 2", "Riff 2")
        val skip3 = sampleTrack("yt:b3", "Rock Artist 3", "Riff 3")
        val skip4 = sampleTrack("yt:b4", "Rock Artist 4", "Riff 4")

        mood.registerBatchOrigins(
            mapOf(
                oldSynth.id to "yt:seed1",
                skip1.id to "yt:seed2",
                skip2.id to "yt:seed2",
                skip3.id to "yt:seed3",
                skip4.id to "yt:seed4",
            )
        )
        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)

        // Два дослушивания укрепляют уверенность вайба (>= 0.75)
        val lockAction = mood.onTrackOutcome(oldSynth, listenedMs = 180_000L, durationMs = 200_000L, completed = true)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertTrue(lockAction.shouldRebuildTail)
        mood.onTrackOutcome(sampleTrack("yt:a2", "Synth Artist 2", "Neon"), listenedMs = 190_000L, durationMs = 200_000L, completed = true)
        assertTrue(mood.moodConfidence >= 0.75f)

        // 1-й и 2-й случайные скипы НЕ ломают устоявшийся вайб (только убирают кластер после 2 скипов одного сида)
        val s1 = mood.onTrackOutcome(skip1, listenedMs = 40_000L, durationMs = 210_000L, completed = false)
        assertEquals(false, s1.shouldRebuildTail)
        val s2 = mood.onTrackOutcome(skip2, listenedMs = 30_000L, durationMs = 210_000L, completed = false)
        assertEquals(false, s2.shouldRebuildTail)
        assertEquals("yt:seed2", s2.dropOriginSeedId)

        // Серия скипов (3-й при снизившейся уверенности) наконец плавно сбрасывает вайб в EXPLORING
        val s3 = mood.onTrackOutcome(skip3, listenedMs = 25_000L, durationMs = 210_000L, completed = false)
        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)
        assertTrue(s3.shouldRebuildTail)
        assertTrue(mood.snapshot().positiveAnchors.isEmpty())

        // Проверка затухания старых якорей: через 10 новых треков самый первый якорь сам выветривается
        val driftMood = OurWaveSessionMood()
        val firstTrack = sampleTrack("yt:first", "Old Era", "Initial")
        driftMood.onTrackOutcome(firstTrack, listenedMs = 200_000L, durationMs = 200_000L, completed = true)
        repeat(10) { idx ->
            driftMood.onTrackOutcome(
                sampleTrack("yt:drift$idx", "New Artist $idx", "Track $idx"),
                listenedMs = 200_000L,
                durationMs = 200_000L,
                completed = true,
            )
        }
        val driftedAnchors = driftMood.snapshot().positiveAnchors.map { it.id }
        assertTrue(firstTrack.id !in driftedAnchors, "Старый якорь должен был затухнуть: $driftedAnchors")
        assertEquals("yt:drift9", driftedAnchors.first())
    }

    @Test
    fun calibrationAnchorsPrependFamiliarTracksInExploringAndStopInLocked() {
        val seeds = listOf(
            sampleTrack("liked:a::1", "Artist A", "Track 1"),
            sampleTrack("yt:b2", "Artist B", "Track 2"),
            sampleTrack("yt:c3", "Artist C", "Track 3"),
            sampleTrack("yt:d4", "Artist D", "Track 4"),
        )
        val resolved = mapOf("liked:a::1" to "vidA1", "yt:b2" to "b2", "yt:c3" to "c3")

        val discoverExploring = OurWaveRanker.buildCalibrationAnchors(
            seedTracks = seeds,
            resolvedVideoIdsBySeedId = resolved,
            mode = OurWaveMode.DISCOVER,
            sessionMood = OurWaveSessionSnapshot(phase = WaveMoodPhase.EXPLORING),
            excludedNormalizedIds = emptySet(),
            excludedTasteKeys = emptySet(),
        )
        assertTrue(discoverExploring.isEmpty(), "В Открытиях не должно подставляться залайканных якорей")

        val personalExploring = OurWaveRanker.buildCalibrationAnchors(
            seedTracks = seeds,
            resolvedVideoIdsBySeedId = resolved,
            mode = OurWaveMode.PERSONAL,
            sessionMood = OurWaveSessionSnapshot(phase = WaveMoodPhase.EXPLORING),
            excludedNormalizedIds = emptySet(),
            excludedTasteKeys = emptySet(),
        )
        assertEquals(1, personalExploring.size)
        assertEquals("yt:vidA1", personalExploring[0].second.id)

        val discoverLocked = OurWaveRanker.buildCalibrationAnchors(
            seedTracks = seeds,
            resolvedVideoIdsBySeedId = resolved,
            mode = OurWaveMode.DISCOVER,
            sessionMood = OurWaveSessionSnapshot(phase = WaveMoodPhase.LOCKED),
            excludedNormalizedIds = emptySet(),
            excludedTasteKeys = emptySet(),
        )
        assertTrue(discoverLocked.isEmpty())
    }

    @Test
    fun neutralListenOverMinuteRecordsSoftAttentionAnchorWithoutLockingOrRebuilding() {
        val mood = OurWaveSessionMood()
        val t1 = sampleTrack("yt:soft1", "Atmospheric Band", "Long Intro")
        val action = mood.onTrackOutcome(t1, listenedMs = 95_000L, durationMs = 210_000L, completed = false)

        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)
        assertEquals(false, action.shouldRebuildTail)
        assertEquals(listOf("yt:soft1"), mood.snapshot().softAttentionAnchors.map { it.id })
    }

    @Test
    fun aiPickedTracksStillRespectArtistCapAndSpacing() {
        val now = 1_765_000_000_000L
        val profile = OurWaveRanker.buildTasteProfile(emptyList(), emptyMap(), now)
        val candidates = buildList {
            repeat(5) { i -> add(sampleTrack("yt:nw$i", "Nightwish", "Epic Song $i")) }
            repeat(10) { i -> add(sampleTrack("yt:other$i", "Other Band $i", "Track $i")) }
        }
        val allNightwishPicked = (0 until 5).mapTo(HashSet()) { "yt:nw$it" }

        for (mode in listOf(OurWaveMode.AI_PROMPT, OurWaveMode.PERSONAL)) {
            val ranked = OurWaveRanker.rankAndDiversify(
                candidates = candidates,
                profile = profile,
                mode = mode,
                limit = 12,
                aiPickedTrackIds = allNightwishPicked,
                random = Random(13),
            )
            val nwIndices = ranked.mapIndexedNotNull { idx, t -> idx.takeIf { t.artists.first().name == "Nightwish" } }
            assertTrue(nwIndices.size <= 2, "mode=$mode: не больше 2 треков одного артиста даже при AI pick: $nwIndices")
            if (nwIndices.size == 2) {
                assertTrue(nwIndices[1] - nwIndices[0] >= 6, "mode=$mode: интервал между повторами >= 6: $nwIndices")
            }
        }
    }

    @Test
    fun skipStreakPersistsAcrossExploringShiftsAndKeepsSkippedArtistsCooled() {
        val mood = OurWaveSessionMood()
        val initialPositiveGen = mood.positiveMoodGeneration

        val s1 = mood.onTrackOutcome(sampleTrack("yt:s1", "Schiller", "Track 1", genre = "trance"), 10_000L, 210_000L, completed = false)
        assertEquals(1, s1.triggeredSkipStreak)
        assertEquals(false, s1.shouldRebuildTail)

        val s2 = mood.onTrackOutcome(sampleTrack("yt:s2", "Nightwish", "Track 2", genre = "metal"), 12_000L, 210_000L, completed = false)
        assertEquals(false, s2.shouldRebuildTail)
        assertEquals(2, s2.triggeredSkipStreak)

        val s3 = mood.onTrackOutcome(sampleTrack("yt:s3", "Timecop1983", "Track 3", genre = "synthwave"), 8_000L, 210_000L, completed = false)
        assertEquals(false, s3.shouldRebuildTail)
        assertEquals(3, s3.triggeredSkipStreak)

        // 4-й скип в EXPLORING запускает rebuild, сохраняя непрерывную серию скипов и охлаждённых артистов/жанры.
        val s4 = mood.onTrackOutcome(sampleTrack("yt:s4", "Marvel83", "Track 4"), 9_000L, 210_000L, completed = false)
        assertTrue(s4.shouldRebuildTail)
        assertEquals(4, s4.triggeredSkipStreak)
        assertEquals(4, mood.totalSkipStreak)

        for (i in 5..15) {
            mood.onTrackOutcome(sampleTrack("yt:s$i", "OtherArtist$i", "Track $i"), 5_000L, 210_000L, completed = false)
        }
        assertEquals(15, mood.totalSkipStreak)
        assertEquals(initialPositiveGen, mood.positiveMoodGeneration)
        val snap = mood.snapshot()
        assertTrue("schiller" in snap.cooledArtists, "Скипнутый артист должен оставаться охлаждённым минимум 15 скипов: ${snap.cooledArtists}")
        assertTrue("trance" in snap.cooledGenres, "Скипнутый жанр должен оставаться охлаждённым минимум 15 скипов: ${snap.cooledGenres}")

        mood.applyAiRecovery(avoidGenres = setOf("synthwave"), switchCluster = true)
        assertEquals(0, mood.totalSkipStreak)
        assertTrue(mood.positiveMoodGeneration > initialPositiveGen)
    }

    @Test
    fun lockedPhaseAlwaysPreservesPositiveAnchorsAfterSkips() {
        val mood = OurWaveSessionMood()
        val cranberries = sampleTrack("yt:cr1", "The Cranberries", "Promises")
        val skip1 = sampleTrack("yt:sk1", "The Killers", "Somebody Told Me")
        val skip2 = sampleTrack("yt:sk2", "The Cure", "Lovesong")

        mood.onTrackOutcome(cranberries, listenedMs = 240_000L, durationMs = 260_000L, completed = true)
        mood.onTrackOutcome(sampleTrack("yt:an1", "Anavae", "Shy Girls"), listenedMs = 195_000L, durationMs = 200_000L, completed = true)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)

        mood.onTrackOutcome(skip1, listenedMs = 10_000L, durationMs = 200_000L, completed = false)
        mood.onTrackOutcome(skip2, listenedMs = 2_000L, durationMs = 200_000L, completed = false)

        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertTrue(
            mood.snapshot().positiveAnchors.isNotEmpty(),
            "В фазе LOCKED positiveAnchors не может становиться пустым после 1–2 скипов",
        )
    }

    @Test
    fun selectDiverseSeedsDoesNotDuplicateArtistWhenDisabled() {
        val now = 1_765_000_000_000L
        val likes = listOf(
            LikedTrackEntry(key = "moby::t1", artist = "Moby", title = "First Cool Hive", genre = "electronic", likedAt = now),
            LikedTrackEntry(key = "moby::t2", artist = "Moby", title = "Landing", genre = "electronic", likedAt = now - 10_000L),
        )
        val seeds = OurWaveRanker.selectDiverseSeeds(
            likes = likes,
            historyFallback = emptyList(),
            maxSeeds = 2,
            nowMs = now,
            allowSoftLikeSeed = false,
            allowDuplicateArtists = false,
            random = Random(7),
        )
        assertEquals(1, seeds.size)
        assertEquals("Moby", seeds.single().artists.first().name)
    }

    @Test
    fun selectDiverseSeedsSkipsSoftLikeWhenDisabledAndAvoidsCooledArtists() {
        val now = 1_765_000_000_000L
        val twoYearsMs = 730L * 86_400_000L
        val likes = listOf(
            LikedTrackEntry(key = "schiller::t1", artist = "Schiller", title = "Fresh 1", genre = "electronic", likedAt = now),
            LikedTrackEntry(key = "roxette::t1", artist = "Roxette", title = "Classic 1", genre = "poprock", likedAt = now - twoYearsMs),
            LikedTrackEntry(key = "garbage::t1", artist = "Garbage", title = "Classic 2", genre = "rock", likedAt = now - twoYearsMs),
            LikedTrackEntry(key = "miles::t1", artist = "Miles Davis", title = "Classic 3", genre = "jazz", likedAt = now - twoYearsMs),
        )
        val softLike = sampleTrack("yt:soft_ksia", "Keep Shelly in Athens", "In Love With Dusk")

        val seeds = OurWaveRanker.selectDiverseSeeds(
            likes = likes,
            historyFallback = emptyList(),
            maxSeeds = 3,
            nowMs = now,
            avoidArtists = setOf("schiller"),
            preferDistinctGenres = true,
            softLikeSeeds = listOf(softLike),
            allowSoftLikeSeed = false,
            random = Random(42),
        )
        assertEquals(3, seeds.size)
        val seedArtists = seeds.map { it.artists.first().name }.toSet()
        assertTrue("Keep Shelly in Athens" !in seedArtists)
        assertTrue("Schiller" !in seedArtists, "Охлаждённый артист не должен пробиваться в сиды: $seedArtists")
        assertTrue("Roxette" in seedArtists)
        assertTrue("Garbage" in seedArtists)
    }

    @Test
    fun newlyLockedVibeSurvivesSingleSkipAndResetsAfterThreeSkips() {
        val mood = OurWaveSessionMood()
        val roxette = sampleTrack("yt:rox1", "Roxette", "Spending My Time")
        val staleLeftover = sampleTrack("yt:old1", "Timecop1983", "Moving On")
        val bad1 = sampleTrack("yt:bad1", "Artist B", "Track B")
        val bad2 = sampleTrack("yt:bad2", "Artist C", "Track C")
        mood.registerBatchOrigins(
            mapOf(
                staleLeftover.id to "yt:old_seed",
                bad1.id to roxette.id,
                bad2.id to roxette.id,
            )
        )

        val locked = mood.onTrackOutcome(roxette, listenedMs = 190_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertTrue(locked.shouldRebuildTail)

        // 1-й скип (особенно старого трека из прошлого хвоста) НЕ должен сбрасывать LOCKED.
        val s1 = mood.onTrackOutcome(staleLeftover, listenedMs = 2_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertEquals(false, s1.shouldRebuildTail)

        // 2-й скип подряд тоже не ломает только что пойманный вайб и не сносит активный якорь.
        val s2 = mood.onTrackOutcome(bad1, listenedMs = 3_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertEquals(false, s2.shouldRebuildTail)
        assertNull(s2.dropOriginSeedId)

        // 3-й скип подряд — чистый выход в EXPLORING и пересборка хвоста.
        val s3 = mood.onTrackOutcome(bad2, listenedMs = 3_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)
        assertTrue(s3.shouldRebuildTail)
    }

    @Test
    fun lockedAnchorOriginCandidatesBoostedAboveUnrelatedSeed() {
        val now = 1_765_000_000_000L
        val likes = (1..6).map { i ->
            LikedTrackEntry(key = "moby::t$i", artist = "Moby", title = "Track $i", likedAt = now)
        }
        val profile = OurWaveRanker.buildTasteProfile(likes, emptyMap(), now)
        val anchor = sampleTrack("yt:ksia_seed", "Keep Shelly in Athens", "Can't Escape")
        val onVibeCand = sampleTrack("yt:cand_vibe", "The Lightning Kids", "Boys")
        val unrelatedLikedCand = sampleTrack("yt:cand_other", "Moby", "Track 1")

        val ranked = OurWaveRanker.rankAndDiversifyDetailed(
            candidates = listOf(unrelatedLikedCand, onVibeCand),
            profile = profile,
            mode = OurWaveMode.PERSONAL,
            limit = 2,
            sessionMood = OurWaveSessionSnapshot(
                phase = WaveMoodPhase.LOCKED,
                moodConfidence = 0.55f,
                positiveAnchors = listOf(anchor),
            ),
            originSeedsByTrackId = mapOf(
                "yt:cand_vibe" to "yt:ksia_seed",
                "yt:cand_other" to "yt:moby_seed",
            ),
            anchorOriginSeedKeys = setOf("yt:ksia_seed"),
            random = Random(1),
        )
        assertEquals("yt:cand_vibe", ranked.tracks.first().id)
        assertTrue(ranked.traceItems.first().moodW >= 2.4f)
    }

    @Test
    fun lowQualityUploadFilterBlocksSlowedSpedUpLyricsBootlegAndKeepsRealSongs() {
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:1", "Navjaxx", "Overloaded (Over Slowed)")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:2", "VXLLAIN", "Distant Echoes (Sped Up)")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:3", "Arrobanosense", "❨𝐒𝐋𝐎𝐖𝐄𝐃❩ CAN'T PRETEND")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:4", "7clouds Rock", "Natalie Imbruglia - Torn (Lyrics)")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:5", "nineteenluvv", "feel the moment [nineteenluvv bootleg]")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:6", "Ava Erhart", "Lil' Drop (128kbit_AAC)")))
        assertTrue(OurWaveRanker.isLowQualityUpload(sampleTrack("yt:7", "Крис Уотсон", "My Love vs. Children (Chris Watson Mashup)")))

        assertTrue(!OurWaveRanker.isLowQualityUpload(sampleTrack("yt:10", "John Mayer", "Slow Dancing in a Burning Room")))
        assertTrue(!OurWaveRanker.isLowQualityUpload(sampleTrack("yt:11", "Coldplay", "Speed of Sound")))
        assertTrue(!OurWaveRanker.isLowQualityUpload(sampleTrack("yt:12", "Roxette", "Spending My Time (2021)")))
        assertTrue(!OurWaveRanker.isLowQualityUpload(sampleTrack("yt:13", "Garbage", "I Think I'm Paranoid")))
    }

    @Test
    fun twoConsecutiveNeutralListensLockVibeAndSurviveSingleStaleSkip() {
        val mood = OurWaveSessionMood()
        val t1 = sampleTrack("yt:n1", "Still Corners", "The Trip", genre = "indie", year = 2018)
        val t2 = sampleTrack("yt:n2", "Cigarettes After Sex", "Apocalypse", genre = "indie", year = 2017)

        val a1 = mood.onTrackOutcome(t1, listenedMs = 110_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)
        assertFalse(a1.shouldRebuildTail)

        val a2 = mood.onTrackOutcome(t2, listenedMs = 120_000L, durationMs = 240_000L, completed = false)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertTrue(a2.shouldRebuildTail)
        assertTrue(mood.snapshot().positiveAnchors.isNotEmpty())

        // Один случайный скип старого хвоста не должен срывать только что пойманный soft-lock.
        val s1 = mood.onTrackOutcome(sampleTrack("yt:stale", "Random Band", "Stale"), 4_000L, 210_000L, completed = false)
        assertEquals(WaveMoodPhase.LOCKED, mood.phase)
        assertFalse(s1.shouldRebuildTail)

        // Второй скип подряд при soft-lock чисто возвращает в EXPLORING и пересобирает хвост.
        val s2 = mood.onTrackOutcome(sampleTrack("yt:bad", "Other Band", "Miss"), 5_000L, 210_000L, completed = false)
        assertEquals(WaveMoodPhase.EXPLORING, mood.phase)
        assertTrue(s2.shouldRebuildTail)
        assertTrue(mood.snapshot().positiveAnchors.isEmpty())
    }

    @Test
    fun clusterRotationCyclesThroughDistinctGenreEraClustersWithoutRepeating() {
        assertEquals("pop:retro", OurWaveRanker.clusterKeyFor("pop", 1991))
        assertEquals("pop:modern", OurWaveRanker.clusterKeyFor("pop", 2020))
        assertEquals("electronics:2000s", OurWaveRanker.clusterKeyFor("electronics", 2005))
        assertEquals("electronics:modern", OurWaveRanker.clusterKeyFor("electronics", 2019))
        assertEquals("gothicmetal", OurWaveRanker.clusterKeyFor("gothicmetal", 2008))

        val now = 1_765_000_000_000L
        val likes = listOf(
            LikedTrackEntry(key = "roxette::1", artist = "Roxette", title = "Joyride", genre = "pop", year = 1991, likedAt = now),
            LikedTrackEntry(key = "modernpop::1", artist = "Modern Pop", title = "Neon", genre = "pop", year = 2021, likedAt = now),
            LikedTrackEntry(key = "garbage::1", artist = "Garbage", title = "Paranoid", genre = "rock", year = 2001, likedAt = now),
            LikedTrackEntry(key = "swimschool::1", artist = "swim school", title = "Green Eyes", genre = "rock", year = 2022, likedAt = now),
            LikedTrackEntry(key = "schiller::1", artist = "Schiller", title = "Ruhe", genre = "electronics", year = 2004, likedAt = now),
            LikedTrackEntry(key = "timecop::1", artist = "Timecop1983", title = "On the Run", genre = "electronics", year = 2018, likedAt = now),
            LikedTrackEntry(key = "enigma::1", artist = "Enigma", title = "Sadeness", genre = "newage", year = 1990, likedAt = now),
            LikedTrackEntry(key = "elysion::1", artist = "ELYSION", title = "Dreamer", genre = "gothicmetal", year = 2009, likedAt = now),
        )
        val totalClusters = 8
        val mood = OurWaveSessionMood()

        val batch1 = OurWaveRanker.selectDiverseSeeds(
            likes = likes,
            historyFallback = emptyList(),
            maxSeeds = 4,
            nowMs = now,
            avoidClusters = mood.snapshot().triedExploreClusters,
            preferDistinctGenres = true,
            allowSoftLikeSeed = false,
            random = Random(11),
        )
        val clusters1 = batch1.map { OurWaveRanker.clusterKeyFor(it.albums.firstOrNull()?.genre, it.albums.firstOrNull()?.year) }.toSet()
        assertEquals(4, clusters1.size)
        mood.recordExploredClusters(clusters1, totalAvailableClusters = totalClusters)

        val batch2 = OurWaveRanker.selectDiverseSeeds(
            likes = likes,
            historyFallback = emptyList(),
            maxSeeds = 4,
            nowMs = now,
            avoidClusters = mood.snapshot().triedExploreClusters,
            preferDistinctGenres = true,
            allowSoftLikeSeed = false,
            random = Random(12),
        )
        val clusters2 = batch2.map { OurWaveRanker.clusterKeyFor(it.albums.firstOrNull()?.genre, it.albums.firstOrNull()?.year) }.toSet()
        assertEquals(4, clusters2.size)
        assertTrue((clusters1 intersect clusters2).isEmpty(), "Второй батч должен брать только непересекающиеся кластеры: $clusters1 vs $clusters2")
        assertEquals(totalClusters, (clusters1 + clusters2).size)

        // После прохождения всех 8 кластеров цикл сбрасывается, но сохраняет batch2, чтобы batch3 не повторял его.
        mood.recordExploredClusters(clusters2, totalAvailableClusters = totalClusters)
        val batch3 = OurWaveRanker.selectDiverseSeeds(
            likes = likes,
            historyFallback = emptyList(),
            maxSeeds = 4,
            nowMs = now,
            avoidClusters = mood.snapshot().triedExploreClusters,
            preferDistinctGenres = true,
            allowSoftLikeSeed = false,
            random = Random(13),
        )
        val clusters3 = batch3.map { OurWaveRanker.clusterKeyFor(it.albums.firstOrNull()?.genre, it.albums.firstOrNull()?.year) }.toSet()
        assertEquals(clusters1, clusters3)
    }

    @Test
    fun exploringInterleavesAllFourClustersAtFrontOfBatch() {
        val now = 1_765_000_000_000L
        val likes = (1..20).map { i ->
            LikedTrackEntry(key = "synth$i::t$i", artist = "Heavy Artist A", title = "Old $i", likedAt = now)
        }
        val profile = OurWaveRanker.buildTasteProfile(likes, emptyMap(), now)
        val candidates = listOf(
            sampleTrack("yt:a1", "Heavy Artist A", "Synth 1"),
            sampleTrack("yt:a2", "Heavy Artist A2", "Synth 2"),
            sampleTrack("yt:b1", "Rock Band B", "Rock 1"),
            sampleTrack("yt:c1", "Pop Band C", "Pop 1"),
            sampleTrack("yt:d1", "Metal Band D", "Metal 1"),
        )
        val origins = mapOf(
            "yt:a1" to "yt:seedA",
            "yt:a2" to "yt:seedA",
            "yt:b1" to "yt:seedB",
            "yt:c1" to "yt:seedC",
            "yt:d1" to "yt:seedD",
        )
        val ranked = OurWaveRanker.rankAndDiversify(
            candidates = candidates,
            profile = profile,
            mode = OurWaveMode.PERSONAL,
            limit = 5,
            sessionMood = OurWaveSessionSnapshot(phase = WaveMoodPhase.EXPLORING),
            originSeedsByTrackId = origins,
            random = Random(5),
        )
        val firstFourOrigins = ranked.take(4).mapNotNull { origins[it.id] }.toSet()
        assertEquals(setOf("yt:seedA", "yt:seedB", "yt:seedC", "yt:seedD"), firstFourOrigins)
    }

    @Test
    fun lockedPurityRejectsYearOnlyAndCrossEraBroadGenreLikes() {
        val graph = ArtistSimilarityGraph(mapOf("roxette" to mapOf("mylene farmer" to 0.35f)))
        val aceOfBase = LikedTrackEntry(key = "aob::1", artist = "Ace of Base", title = "All That She Wants", genre = "pop", year = 1993)
        val lanaModern = LikedTrackEntry(key = "lana::1", artist = "Lana Del Rey", title = "Venice", genre = "pop", year = 2019)
        val myleneSimilar = LikedTrackEntry(key = "mf::1", artist = "Mylene Farmer", title = "California", genre = "pop", year = 2015)
        val scarletDarkwave = LikedTrackEntry(key = "sd::1", artist = "Scarlet Dorn", title = "Heavy", genre = "darkwave", year = 1992)
        val stiveNewage = LikedTrackEntry(key = "sm::1", artist = "Stive Morgan", title = "Space", genre = "newage", year = 2018)

        assertTrue(
            OurWaveRanker.isCompatibleLockedExtraSeed(
                entry = aceOfBase,
                anchorArtists = setOf("roxette"),
                anchorGenres = setOf("pop"),
                anchorYears = setOf(1991),
                avoidArtists = emptySet(),
                cooledGenres = emptySet(),
                similarityGraph = graph,
            )
        )
        assertFalse(
            OurWaveRanker.isCompatibleLockedExtraSeed(
                entry = lanaModern,
                anchorArtists = setOf("roxette"),
                anchorGenres = setOf("pop"),
                anchorYears = setOf(1991),
                avoidArtists = emptySet(),
                cooledGenres = emptySet(),
                similarityGraph = graph,
            )
        )
        assertTrue(
            OurWaveRanker.isCompatibleLockedExtraSeed(
                entry = myleneSimilar,
                anchorArtists = setOf("roxette"),
                anchorGenres = setOf("pop"),
                anchorYears = setOf(1991),
                avoidArtists = emptySet(),
                cooledGenres = emptySet(),
                similarityGraph = graph,
            )
        )
        assertTrue(
            OurWaveRanker.isCompatibleLockedExtraSeed(
                entry = stiveNewage,
                anchorArtists = setOf("enigma"),
                anchorGenres = setOf("newage"),
                anchorYears = setOf(1990),
                avoidArtists = emptySet(),
                cooledGenres = emptySet(),
                similarityGraph = ArtistSimilarityGraph.EMPTY,
            )
        )

        // В vibeMatchedLike совпадение только по году (без жанра/артиста/сходства) не должно пропускать чужой жанр.
        assertFalse(
            OurWaveRanker.isVibeMatchedLike(
                entry = scarletDarkwave,
                radioArtists = emptySet(),
                anchorArtists = setOf("roxette"),
                lockedGenres = setOf("pop"),
                lockedYears = listOf(1991),
                similarityGraph = graph,
            )
        )
        assertFalse(
            OurWaveRanker.isVibeMatchedLike(
                entry = lanaModern,
                radioArtists = emptySet(),
                anchorArtists = setOf("roxette"),
                lockedGenres = setOf("pop"),
                lockedYears = listOf(1991),
                similarityGraph = graph,
            )
        )
        assertTrue(
            OurWaveRanker.isVibeMatchedLike(
                entry = aceOfBase,
                radioArtists = emptySet(),
                anchorArtists = setOf("roxette"),
                lockedGenres = setOf("pop"),
                lockedYears = listOf(1991),
                similarityGraph = graph,
            )
        )
    }

    @Test
    fun poisonedCyrillicRadioFilterStripsRegionalChartBackfillForLatinSeeds() {
        val latinSeed = sampleTrack("yt:seed", "Overgrown", "Waiting Room")
        val pollutedWithEnoughClean = listOf(
            sampleTrack("yt:r1", "OG Buda", "Грусть"),
            sampleTrack("yt:r2", "SHAMAN", "Я русский"),
            sampleTrack("yt:r3", "ДДТ", "Осень"),
            sampleTrack("yt:r4", "Ленинград", "Вояж"),
            sampleTrack("yt:r5", "Баста", "Сансара"),
            sampleTrack("yt:c1", "Timecop1983", "On the Run"),
            sampleTrack("yt:c2", "FM-84", "Running in the Night"),
            sampleTrack("yt:c3", "The Midnight", "Sunset"),
        )
        val filtered = OurWaveRanker.filterPoisonedRadioTracks(
            seed = latinSeed,
            tracks = pollutedWithEnoughClean,
            userLikesCyrillicRatio = 0.05f,
        )
        assertEquals(listOf("yt:c1", "yt:c2", "yt:c3"), filtered.map { it.id })

        // Если после вычистки кириллицы осталось < 3 треков — весь загрязнённый ответ выбрасывается целиком.
        val heavilyPolluted = pollutedWithEnoughClean.take(7) // 5 cyrillic + 2 latin
        val discarded = OurWaveRanker.filterPoisonedRadioTracks(
            seed = latinSeed,
            tracks = heavilyPolluted,
            userLikesCyrillicRatio = 0.05f,
        )
        assertTrue(discarded.isEmpty())

        // Если сам сид кириллический или у пользователя >= 20% кириллических лайков — ответ не трогаем.
        val cyrillicSeed = sampleTrack("yt:ru", "Кино", "Группа крови")
        assertEquals(
            pollutedWithEnoughClean.size,
            OurWaveRanker.filterPoisonedRadioTracks(cyrillicSeed, pollutedWithEnoughClean, 0.05f).size,
        )
        assertEquals(
            pollutedWithEnoughClean.size,
            OurWaveRanker.filterPoisonedRadioTracks(latinSeed, pollutedWithEnoughClean, 0.30f).size,
        )
    }
}

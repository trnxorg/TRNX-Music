package io.github.audiz.wave

import io.github.audiz.external.normalizeCanonicalTrackId
import io.github.audiz.likes.toLikedTrackEntry
import io.github.audiz.likes.toPlaybackTrackInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OurWaveRoutingTest {
    private fun song(id: String, title: String = id, artist: String = "Artist $title") =
        FullTrackInfo(id = id, title = title, artists = listOf(FullArtistInfo(0, artist)), durationMs = 210_000)

    private val favorite = song("dz:102", "Around the World", "Daft Punk")
    private val disk = song("local:/Music/Track.flac", "Local track")
    private val newSong = song("ytm:0123456789a", "Discovery")

    private fun engine(
        liked: List<FullTrackInfo> = listOf(favorite),
        local: suspend () -> List<FullTrackInfo> = { throw AssertionError("Unexpected library scan") },
        backup: (suspend (FullTrackInfo) -> WaveRadio?)? = null,
        cloud: (suspend (FullTrackInfo) -> WaveRadio?)? = null,
        enableCloud: Boolean = false,
        radio: suspend (FullTrackInfo) -> WaveRadio? = { throw AssertionError("Unexpected radio request") },
    ) = OurWaveEngine(
        getLikes = { liked.map { it.toLikedTrackEntry() } },
        getHistory = { emptyList() },
        getArtistScores = { _, _ -> emptyMap() },
        radio = radio,
        deezerRadio = backup,
        soundCloudRadio = cloud,
        soundCloudEnabled = { enableCloud },
        getDownloadedTracks = local,
        isTrackDisliked = { it.id == "hidden" },
        shouldSkipTrack = { it.id == "blocked" },
        isRecentRepeat = { it.id == "recent" },
        nowMs = { 1_800_000_000_000L },
    )

    @Test
    fun offlineUsesOnlyLocalTracksAndHonorsFilters() = runTest {
        var scans = 0
        val engine = engine(local = {
            scans++
            listOf(disk, disk, song("hidden"), song("blocked"), song("recent"), song("excluded"))
        })
        val result = engine.generateBatch(listOf(OurWaveSeeds.OFFLINE), excludedIds = setOf("excluded"))
        assertEquals(listOf(disk), result)
        assertEquals(1, scans)
    }

    @Test
    fun emptyProfileNeverSendsFilenamesToOnlineRadio() = runTest {
        val engine = engine(liked = emptyList(), local = { listOf(disk) })
        assertEquals(listOf(disk), engine.generateBatch(listOf(OurWaveSeeds.PERSONAL)))
    }

    @Test
    fun discoverDoesNotFallBackToFavoritesEvenWithAnotherSourceId() = runTest {
        val same = favorite.copy(id = "ytm:abcdefghijk")
        val radio = engine(local = { listOf(favorite.copy(id = "local:/favorite.flac")) }) { WaveRadio("origin", listOf(same)) }
        assertTrue(radio.generateBatch(listOf(OurWaveSeeds.DISCOVER)).isEmpty())
    }

    @Test
    fun discoveryKeepsSourceIdsAndRemovesYoutubeAliases() = runTest {
        val engine = engine { seed ->
            assertEquals(favorite, seed)
            WaveRadio("abcdefghijk", listOf(newSong, newSong.copy(id = "yt:0123456789a")))
        }
        val result = engine.generateBatchWithMeta(listOf(OurWaveSeeds.DISCOVER))
        assertEquals(listOf(newSong), result.tracks)
        assertEquals("yt:abcdefghijk", result.trackOriginSeeds["yt:0123456789a"])
    }

    @Test
    fun oneBrokenRadioDoesNotEraseOtherResponsesOrProbeEveryLike() = runTest {
        var requests = 0
        val engine = engine(liked = (1..9).map { song("$it") }) {
            when (++requests) {
                1 -> throw IllegalStateException("unavailable")
                2 -> WaveRadio("origin", listOf(newSong))
                else -> { delay(80_000); null }
            }
        }
        assertEquals(listOf(newSong), engine.generateBatch(listOf(OurWaveSeeds.DISCOVER)))
        assertEquals(3, requests)
    }

    @Test
    fun slowColdSearchCanSucceedAndRemainingSeedsShareOneDeadline() = runTest {
        var requests = 0
        val engine = engine(liked = (1..5).map { song("$it") }) {
            if (++requests == 1) {
                delay(7_500)
                WaveRadio("origin", listOf(newSong))
            } else {
                delay(60_000)
                null
            }
        }
        assertEquals(listOf(newSong), engine.generateBatch(listOf(OurWaveSeeds.DISCOVER)))
        assertEquals(3, requests)
        assertEquals(12_000L, testScheduler.currentTime)
    }

    @Test
    fun onlyImplicitLocalFallbackCarriesAReason() = runTest {
        val wave = engine(local = { listOf(disk) }) { null }
        val fallback = wave.generateBatchWithMeta(listOf(OurWaveSeeds.PERSONAL))
        assertEquals(listOf(disk), fallback.tracks)
        assertTrue(!fallback.fallbackReason.isNullOrBlank())
        assertEquals(null, wave.generateBatchWithMeta(listOf(OurWaveSeeds.OFFLINE)).fallbackReason)
    }

    @Test
    fun filteredRadioFallsBackWithoutPlayingAHiddenTrack() = runTest {
        val wave = engine(local = { listOf(disk) }) { WaveRadio("origin", listOf(song("hidden"))) }
        assertEquals(listOf(disk), wave.generateBatch(listOf(OurWaveSeeds.DISCOVER)))
    }

    @Test
    fun artistRadioIsAReserveAndNeverReplacesASpecificSong() = runTest {
        val song = song("dz:193", "Discovery")
        var requests = 0
        val service: suspend (FullTrackInfo) -> WaveRadio = { requests++; WaveRadio("27", listOf(song)) }
        val fallback = engine(backup = service) { null }
        val result = fallback.generateBatchWithMeta(listOf(OurWaveSeeds.DISCOVER))
        assertEquals(listOf(song), result.tracks)
        assertEquals("dz:artist:27", result.trackOriginSeeds["dz:193"])
        assertTrue(fallback.generateBatch(listOf(OurWaveSeeds.trackSeed(favorite.id)), favorite).isEmpty())
        val direct = engine(backup = service) { WaveRadio("origin", listOf(newSong)) }
        assertEquals(listOf(newSong), direct.generateBatch(listOf(OurWaveSeeds.DISCOVER)))
        assertEquals(1, requests)
    }

    @Test
    fun failedTrackRadioNeverPlaysUnrelatedLocalFiles() = runTest {
        val radio = engine { null }
        val tracks = radio.generateBatch(listOf(OurWaveSeeds.trackSeed(favorite.id)), favorite)
        assertTrue(tracks.isEmpty())
    }

    @Test
    fun cancellationDoesNotStartFallback() = runTest {
        val radio = engine { throw CancellationException() }
        assertFailsWith<CancellationException> { radio.generateBatch(listOf(OurWaveSeeds.PERSONAL)) }
    }

    @Test
    fun recommendationsDoNotRewriteFavoriteOrPathIds() {
        for (id in listOf("ytm:abcdefghijk", "sc:404", "dz:34", "873:345", "local:/Music/a:b.flac")) {
            val track = song(id)
            assertEquals(track, track.toLikedTrackEntry().toPlaybackTrackInfo())
        }
        assertEquals("yt:abcdefghijk", normalizeCanonicalTrackId("ytm:abcdefghijk"))
        assertEquals(disk.id, normalizeCanonicalTrackId(disk.id))
    }

    @Test
    fun soundCloudIsOptInAndNeverChangesTrackOrOfflineRadio() = runTest {
        val related = song("sc:777", "Cloud")
        var requests = 0
        val cloud: suspend (FullTrackInfo) -> WaveRadio? = {
            requests++
            WaveRadio("123", listOf(related))
        }
        val off = engine(cloud = cloud, radio = { WaveRadio("mix", listOf(newSong)) })
        assertEquals(listOf(newSong), off.generateBatch(listOf(OurWaveSeeds.DISCOVER)))
        val on = engine(cloud = cloud, enableCloud = true, local = { listOf(disk) }, radio = { null })
        assertEquals(listOf(disk), on.generateBatch(listOf(OurWaveSeeds.OFFLINE)))
        assertTrue(on.generateBatch(listOf(OurWaveSeeds.trackSeed(favorite.id)), favorite).isEmpty())
        assertEquals(0, requests)
        val result = on.generateBatchWithMeta(listOf(OurWaveSeeds.DISCOVER))
        assertEquals(listOf(related), result.tracks)
        assertTrue(result.fallbackReason != null)
        assertEquals(1, requests)
        val mix = engine(cloud = cloud, enableCloud = true, radio = { WaveRadio("mix", listOf(newSong)) })
        val mixed = mix.generateBatchWithMeta(listOf(OurWaveSeeds.DISCOVER))
        assertEquals(setOf(newSong, related), mixed.tracks.toSet())
        assertEquals(null, mixed.fallbackReason)
    }

    @Test
    fun repeatsAffectRecommendationsButNeverBecomeFavorites() {
        val entry = io.github.audiz.player.TrackPlayStatEntry(
            "artist::title", "sc:1", artist = "Artist", title = "Title", completedCount = 2,
        )
        assertTrue(entry.isSoftLiked())
        assertTrue(!entry.copy(completedCount = 1).isSoftLiked())
        assertTrue(!entry.copy(skipCount = 2).isSoftLiked())
        assertTrue(!entry.copy(recentSkips = 1).isSoftLiked())
        val profile = OurWaveRanker.buildTasteProfile(emptyList(), emptyMap(), 100L, listOf(entry))
        assertTrue(profile.likedKeys.isEmpty())
        assertEquals(setOf(entry.key), profile.softLikedKeys)
        assertTrue((profile.artistWeights["artist"] ?: 0f) > 0f)
        val repeated = entry.copy(completedCount = 3).toFullTrackInfo()
        val likes = listOf(favorite.toLikedTrackEntry())
        val seeds = OurWaveRanker.selectDiverseSeeds(likes, emptyList(), nowMs = 100L, softLikeSeeds = listOf(repeated))
        assertEquals(1, seeds.count { it.id == repeated.id })
        assertTrue(OurWaveRanker.selectDiverseSeeds(
            likes, emptyList(), maxSeeds = 2, nowMs = 100L, softLikeSeeds = listOf(repeated),
        ).none { it.id == repeated.id })
        val alreadyLiked = OurWaveRanker.buildTasteProfile(
            likes, emptyMap(), 100L, listOf(entry.copy(key = likes.single().key)),
        )
        assertTrue(alreadyLiked.softLikedKeys.isEmpty())
    }
}

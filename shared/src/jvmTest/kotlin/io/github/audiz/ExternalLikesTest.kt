package io.github.audiz

import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ExternalLikesTest {
    private val ids = listOf("dz:123", "ytm:abCDEfG1245", "sc:123")

    private fun song(id: String) = FullTrackInfo(
        id = id,
        title = "Song $id",
        artists = listOf(FullArtistInfo(id = 1, name = "Artist $id")),
        albums = listOf(FullAlbumInfo(id = 2, title = "Album $id")),
        durationMs = 150_000,
        coverUri = "cover-$id",
    )

    private fun like(id: String, catalog: FullTrackInfo?, wave: FullTrackInfo?) =
        externalLikeMetadata(id, catalog, wave, "Playing", "Artist", 123_000, null)

    @Test
    fun currentCatalogEntryWinsOverStaleWaveAndKeepsItsOwnArtwork() {
        for (id in ids) {
            assertEquals(song(id), like(id, song(id), song("123")))
            assertEquals(song(id), like(id, null, song(id)))
            assertEquals(song(id), like(id, song("123"), song(id)))
        }
    }

    @Test
    fun missingCatalogDataNeverUsesAnUnrelatedWave() {
        val stale = song("123")
        for (id in ids) {
            assertNull(stale.forPlayer(id))
            val saved = like(id, null, stale)
            assertEquals("Playing", saved.title)
            assertEquals("Artist", saved.artists.single().name)
            assertEquals(123_000L, saved.durationMs)
            assertTrue(saved.albums.isEmpty())
            assertNull(saved.coverUri)
            assertEquals(id, saved.favoriteId())
        }
        assertEquals(stale, stale.forPlayer(null))
    }

    @Test
    fun replacementAudioDoesNotOwnTheYandexLike() {
        val yandex = song("123").copy(realId = "dz:123")
        assertEquals("123", yandex.favoriteId())
        assertEquals("Playing", like("dz:123", yandex, null).title)
        assertEquals("dz:123", song("dz:123").copy(realId = "123").favoriteId())
        assertEquals("sc:123", song("sc:123").copy(realId = "123").favoriteId())
    }

    @Test
    fun blankFieldsFallBackToTheCurrentPlayerOnly() {
        val id = "ytm:123456789ab"
        val saved = externalLikeMetadata(id, FullTrackInfo(id = id, title = "", coverUri = " "),
            song("123"), "Playing", "Singer", 42_000, "artwork")
        assertEquals("Playing", saved.title)
        assertEquals("Singer", saved.artists.single().name)
        assertEquals(42_000L, saved.durationMs)
        assertEquals("artwork", saved.coverUri)
    }

    @Test
    fun addingANewLikeDuringRefreshDoesNotReplaceIt() = runBlocking {
        val initial = song("dz:123").copy(title = "")
        val other = song("dz:456")
        val likes = mutableListOf(initial)
        assertTrue(likes.repairMissing({ it.title.isBlank() }) {
            likes.add(0, other)
            song(it.id)
        })
        assertEquals(listOf(other, song(initial.id)), likes)
    }

    @Test
    fun deletedOrEditedLikesStayUntouchedWhenResponseArrives() = runBlocking {
        val first = song("dz:123")
        val next = song("dz:456")
        val edited = next.copy(title = "Edited")
        val likes = mutableListOf(first, next)
        assertFalse(likes.repairMissing({ true }) {
            if (it == first) likes.remove(first) else likes[0] = edited
            it.copy(title = "Outdated")
        })
        assertEquals(listOf(edited), likes)
    }

    @Test
    fun failedRefreshDoesNotAffectOtherLikesAndCancellationPropagates() {
        val likes = mutableListOf(1, 2)
        runBlocking {
            assertTrue(likes.repairMissing({ true }) { if (it == 1) error("Offline") else 3 })
        }
        assertEquals(listOf(1, 3), likes)
        assertFailsWith<CancellationException> {
            runBlocking { likes.repairMissing({ true }) { throw CancellationException() } }
        }
    }

    @Test
    fun combinedLikesResolveCoversByCatalogAndStableId() {
        val dz = DeezerLikesStore.DzTrack(7890143, "DZ", "Singer", 123_000, "deezer-art")
        val yt = YtmLikesStore.YtTrack("7890143", "YT", "Singer", durationMs = 123_000, coverUrl = "youtube-art")
        DeezerLikesStore.tracks.add(0, dz)
        YtmLikesStore.tracks.add(0, yt)
        try {
            assertEquals("deezer-art", catalogLikeCover("dz:7890143"))
            assertEquals("youtube-art", catalogLikeCover("ytm:7890143"))
            assertNull(catalogLikeCover("7890143"))
            assertNull(catalogLikeCover("local:dz:7890143"))
        } finally {
            DeezerLikesStore.tracks.remove(dz)
            YtmLikesStore.tracks.remove(yt)
        }
    }
    @Test
    fun favoritesKeepDifferentPublicationsAndAliasOnlyTheSameVideo() {
        val video = "abCDEfG1245"
        val rows = listOf("yt:$video", "ytm:$video", "ytm:abCDEfG1246", "sc:123", "dz:123", "123:321")
            .map { song(it).copy(title = "Same song") }
        val collection = combineFavorites(rows.take(3), rows.drop(3))
        assertEquals(listOf("ytm:$video", "ytm:abCDEfG1246", "sc:123", "dz:123", "123:321"), collection.map { it.id })
        assertEquals("123", collection.last().yandexPlaylistId())
        assertNull(song("sc:123").copy(realId = "123").yandexPlaylistId())
        assertNull(trackLikeSource("yt:artist:UC123"))
        assertNull(trackLikeSource("yt:browse:VL123"))
        assertEquals("ytm:$video", song("yt:$video").favoriteId())
        assertEquals("ytm:$video", "local:yt:$video".publicationKey())
        assertEquals("C:/music/test.mp3", "local:C:/music/test.mp3".publicationKey())
    }

    @Test
    fun spotifyUrisRemainDistinctFromEachOtherAndOtherServices() {
        val first = "spotify:track:0123456789ABCDEFGHIJKL"
        val second = "spotify:track:0123456789ABCDEFGHIJKM"
        val keys = listOf(first, second, "ytm:abCDEfG1245", "sc:123", "dz:123")
        val songs = keys.map { song(it).copy(title = "Same song") }
        assertEquals(keys, combineFavorites(songs, songs).map { it.id })
        for (id in listOf(first, second)) {
            assertEquals(TrackLikeSource.SPOTIFY, trackLikeSource(id))
            assertEquals(id, song(id).favoriteId())
            assertEquals(id, "local:$id".publicationKey())
            assertNull(song(id).yandexPlaylistId())
        }
        assertNull(trackLikeSource("spotify:album:0123456789ABCDEFGHIJKL"))
    }

    @Test
    fun pinnedAudioFollowsAliasesButNotOtherReleases() {
        val keys = io.github.audiz.fckcensor.YtmFallback
        val id = "ytm:abCDEfG1245"
        val saved = keys.getOverride(id)
        try {
            keys.setOverride(id, "sc:123")
            assertEquals("sc:123", keys.getOverride("local:yt:abCDEfG1245"))
            assertFalse(keys.scopeAffects(id, "ytm:abCDEfG1246"))
            assertEquals(id, song(id).favoriteId())
        } finally {
            keys.setOverride(id, saved)
        }
    }
}

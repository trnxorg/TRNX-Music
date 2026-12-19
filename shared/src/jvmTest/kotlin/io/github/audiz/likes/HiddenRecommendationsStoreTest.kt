package io.github.audiz.likes

import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HiddenRecommendationsStoreTest {

    @Test
    fun hidesTracksCrossSourceAndArtistsIncludingFeaturesAndPersists() = runBlocking {
        var savedJson: String? = null
        val scope = CoroutineScope(coroutineContext + Job())
        val store = HiddenRecommendationsStore(
            scope = scope,
            getMusicStoragePath = { "/music" },
            readStorage = { savedJson },
            writeStorage = { _, content ->
                savedJson = content
                true
            },
            nowMs = { 1_765_000_000_000L },
        )

        try {
            store.loadFromDisk()

            val ytTrack = FullTrackInfo(
                id = "yt:badVid1",
                title = "Annoying Hit",
                artists = listOf(FullArtistInfo(0L, "Some Singer")),
            )
            val yandexSameTrack = FullTrackInfo(
                id = "998877",
                title = "Annoying Hit",
                artists = listOf(FullArtistInfo(1L, "Some Singer")),
            )
            val rapperSolo = FullTrackInfo(
                id = "yt:rap1",
                title = "Flex",
                artists = listOf(FullArtistInfo(0L, "Русский Рэпер")),
            )
            val rapperFeat = FullTrackInfo(
                id = "123456",
                title = "Collab",
                artists = listOf(FullArtistInfo(2L, "Pop Star, Русский Рэпер")),
            )

            assertTrue(store.toggleHiddenTrack(ytTrack))
            assertTrue(store.isTrackHidden(ytTrack))
            assertTrue(store.isTrackHidden(yandexSameTrack))
            assertTrue(store.isHiddenFromRecommendations(yandexSameTrack))

            assertTrue(store.toggleHiddenArtist("Русский Рэпер"))
            assertTrue(store.isArtistHidden("русский рэпер"))
            assertTrue(store.isHiddenFromRecommendations(rapperSolo))
            assertTrue(store.isHiddenFromRecommendations(rapperFeat))

            delay(50)
            assertTrue(!savedJson.isNullOrBlank())

            // Reload in a fresh store instance
            val scope2 = CoroutineScope(coroutineContext + Job())
            val reloaded = HiddenRecommendationsStore(
                scope = scope2,
                getMusicStoragePath = { "/music" },
                readStorage = { savedJson },
                writeStorage = { _, content ->
                    savedJson = content
                    true
                },
            )
            try {
                reloaded.loadFromDisk()
                assertTrue(reloaded.isHiddenFromRecommendations(yandexSameTrack))
                assertTrue(reloaded.isHiddenFromRecommendations(rapperFeat))

                assertFalse(reloaded.toggleHiddenTrack(yandexSameTrack))
                assertFalse(reloaded.isTrackHidden(ytTrack))
                assertFalse(reloaded.toggleHiddenArtist("Русский Рэпер"))
                assertFalse(reloaded.isHiddenFromRecommendations(rapperFeat))
            } finally {
                reloaded.close()
                scope2.cancel()
            }
        } finally {
            store.close()
            scope.cancel()
        }
    }
}

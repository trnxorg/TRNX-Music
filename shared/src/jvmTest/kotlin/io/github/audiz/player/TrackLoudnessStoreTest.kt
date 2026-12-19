package io.github.audiz.player

import io.github.audiz.models.TrackR128Info
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TrackLoudnessStoreTest {

    @Test
    fun recordsFindsAndRemovesSavedTrackLoudnessByPathAndTaste() = runBlocking {
        val storage = HashMap<String, String>()
        val scope = CoroutineScope(coroutineContext + Job())
        val store = TrackLoudnessStore(
            scope = scope,
            getMusicStoragePath = { "/tmp/music" },
            readStorage = { storage[it] },
            writeStorage = { path, content ->
                storage[path] = content
                true
            },
        )
        try {
            store.loadFromDisk()
            store.recordSavedTrack(
                filePath = "/tmp/music/YouTube/Enigma/Enigma — Mea Culpa.m4a",
                artist = "Enigma",
                title = "Mea Culpa",
                loudnessDb = -11.200001,
            )
            store.recordSavedTrack(
                filePath = "/tmp/music/LQ/Roxette/Roxette — It Must Have Been Love.m4a",
                artist = "Roxette",
                title = "It Must Have Been Love",
                loudnessDb = null,
                r128 = TrackR128Info(integratedLoudness = -10.8, truePeak = -0.5),
            )

            assertEquals(
                -11.2,
                store.findLoudnessDb("local:/tmp/music/YouTube/Enigma/Enigma — Mea Culpa.m4a"),
            )
            assertEquals(
                -11.2,
                store.findLoudnessDb(null, artist = "Enigma", title = "Mea Culpa"),
            )
            assertEquals(
                3.2,
                store.findLoudnessDb(null, artist = "Roxette", title = "It Must Have Been Love"),
            )

            store.removeTrack("/tmp/music/YouTube/Enigma/Enigma — Mea Culpa.m4a", "Enigma", "Mea Culpa")
            assertNull(store.findLoudnessDb("/tmp/music/YouTube/Enigma/Enigma — Mea Culpa.m4a"))
            assertNull(store.findLoudnessDb(null, artist = "Enigma", title = "Mea Culpa"))
        } finally {
            store.close()
            scope.cancel()
        }
    }

    @Test
    fun metadataDoesNotCrossLibraryRoots() = runBlocking {
        var root = "/first"
        val scope = CoroutineScope(coroutineContext + Job())
        val store = TrackLoudnessStore(scope, { root }, { null }, { _, _ -> true })
        try {
            store.loadFromDisk()
            store.recordSavedTrack("/first/one.flac", "Same", "Song", 5.0)
            assertEquals(5.0, store.findLoudnessDb("/first/one.flac"))
            root = "/second"
            store.loadFromDisk()
            assertNull(store.findLoudnessDb("/first/one.flac"))
            assertNull(store.findLoudnessDb(null, "Same", "Song"))
        } finally {
            store.close()
            scope.cancel()
        }
    }
}

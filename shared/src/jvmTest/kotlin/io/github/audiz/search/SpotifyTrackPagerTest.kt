package io.github.audiz.search

import kotlinx.coroutines.*
import kotlin.test.*

class SpotifyTrackPagerTest {
    private fun song(n: Int) = SpotifyRow("track", n.toString(), "Song $n", "", null)
    private fun page(first: Int, last: Int, next: Int?) = SpotifyPage((first..last).map(::song), next)
    private fun initial() = SpotifyTrackPager(page(1, 5, 0))

    @Test fun shortMixedPageFillsOnceWithoutScrolling() = runBlocking {
        val pager = SpotifyTrackPager(page(1, 4, 0))
        for (key in listOf(null, "spotify:artist:4", song(3).uri)) pager.fillViewport(key)
        assertFalse(pager.requested)
        pager.fillViewport(song(4).uri)
        assertTrue(pager.requested)
        pager.load { page(1, 20, 20) }
        assertEquals(20, pager.tracks.size)
        pager.fillViewport(song(20).uri)
        assertFalse(pager.requested)
        pager.approach(song(20).uri)
        assertTrue(pager.requested)
    }

    @Test fun onlyApproachingTheFinalThreeSongsStartsPrefetch() {
        val pager = initial()
        for (key in listOf(null, "spotify:artist:4", "spotify:album:5", song(1).uri, song(2).uri)) {
            pager.approach(key)
            assertFalse(pager.requested)
        }
        pager.approach(song(3).uri)
        assertTrue(pager.requested)
    }

    @Test fun appendsByIdInOriginalOrderAndAdvancesByRawOffset() = runBlocking {
        val pager = initial()
        val focused = pager.tracks[2]
        pager.approach(focused.uri)
        pager.load { offset ->
            assertEquals(0, offset)
            page(1, 20, 20)
        }
        assertSame(focused, pager.tracks[2])
        assertEquals(20, pager.tracks.size)
        pager.approach(song(18).uri)
        pager.load { offset ->
            assertEquals(20, offset)
            page(16, 35, 40)
        }
        assertEquals((1..35).map(::song), pager.tracks)
        pager.approach(song(35).uri)
        pager.load { offset ->
            assertEquals(40, offset)
            page(31, 50, null)
        }
        pager.approach(song(50).uri)
        assertFalse(pager.requested)
    }

    @Test fun retryIsExplicitAndKeepsTheFailedPageAndExistingTracks() = runBlocking {
        val pager = initial()
        pager.approach(song(4).uri)
        pager.load { error("Offline") }
        pager.approach(song(5).uri)
        assertTrue(pager.failed)
        assertFalse(pager.requested)
        assertEquals(5, pager.tracks.size)
        pager.retry()
        pager.load { offset ->
            assertEquals(0, offset)
            page(1, 20, 20)
        }
        assertFalse(pager.failed)
        assertEquals(20, pager.tracks.size)
    }

    @Test fun repeatingOrOverlappingWebPagesCannotSpin() = runBlocking {
        val pager = initial()
        pager.approach(song(3).uri)
        val offsets = mutableListOf<Int>()
        pager.load { offset ->
            offsets.add(offset)
            page(1, 5, offset + 5)
        }
        assertEquals(listOf(0, 5), offsets)
        pager.approach(song(5).uri)
        assertFalse(pager.requested)
        assertEquals(5, pager.tracks.size)
    }

    @Test fun lateResultIsDiscardedWhenLeavingSearch() = runBlocking {
        val old = initial()
        val gate = CompletableDeferred<Unit>()
        old.approach(song(3).uri)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            old.load {
                withContext(NonCancellable) { gate.await() }
                page(1, 20, 20)
            }
        }
        job.cancel()
        val fresh = SpotifyTrackPager(page(80, 84, 0))
        gate.complete(Unit)
        job.join()
        assertFalse(old.failed)
        assertFalse(old.requested)
        assertEquals(5, old.tracks.size)
        assertEquals((80..84).map(::song), fresh.tracks)
    }
}

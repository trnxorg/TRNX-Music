package io.github.audiz.wave

import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WaveRadioCacheTest {
    private val songs = listOf(FullTrackInfo(id = "ytm:0123456789a", title = "Song"))

    @Test
    fun concurrentLookupsShareResultsAndThrottleOnlyRequests() = runTest {
        val calls = mutableListOf<Long>()
        val cache = WaveRadioCache({ testScheduler.currentTime }, { 0 }, { true })
        suspend fun request() = cache.get("seed", null, {
            calls.add(testScheduler.currentTime)
            "id"
        }) {
            calls.add(testScheduler.currentTime)
            songs
        }
        val first = async { request() }
        val second = async { request() }
        assertEquals(false, first.await()?.cached)
        assertEquals(true, second.await()?.cached)
        assertEquals(listOf(0L, 250L), calls)
        assertEquals(250L, testScheduler.currentTime)
    }

    @Test
    fun sessionChangeRejectsPendingResultsAndCachedIds() = runTest {
        var generation = 0
        val cache = WaveRadioCache({ testScheduler.currentTime }, { generation }, { true })
        assertNull(cache.get("seed", null, { "id" }) { generation++; songs })
        val result = cache.get("seed", null, { "other" }) { songs }
        assertEquals("other", result?.videoId)
        generation++
        assertNull(cache.get("seed", null, { null }) { error("Old session") })
    }

    @Test
    fun cachedRadioSurvivesThrottlingButExpiresBeforeSeedMatch() = runTest {
        var now = 0L
        var online = true
        val cache = WaveRadioCache({ now }, { 0 }, { online })
        assertNull(cache.get("seed", null, { "id" }) { emptyList() })
        assertEquals(false, cache.get("seed", null, { error("cached") }) { songs }?.cached)
        online = false
        assertEquals(true, cache.get("seed", "id", { error("known") }) { error("cached") }?.cached)
        now += 21 * 60_000
        assertNull(cache.get("seed", null, { error("cached") }) { error("offline") })
        online = true
        assertEquals(false, cache.get("seed", null, { error("cached") }) { songs }?.cached)
        now += 10 * 60_000
        assertNull(cache.get("seed", null, { null }) { error("expired") })
    }
}

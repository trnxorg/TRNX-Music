package io.github.audiz.torrent

import io.github.audiz.fckcensor.TorrentSearch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackerSearchControllerTest {
    @Test fun prefillStaysLocalUntilSearchAndLoginResumesTheSameQuery() = runBlocking {
        val old = Trackers.direct
        var signedIn = false
        val queries = mutableListOf<String>()
        Trackers.direct = object : DirectTracker {
            override fun hasSession() = signedIn
            override suspend fun verify() = "user"
            override suspend fun logout() { signedIn = false }
            override suspend fun search(query: String, quality: String): List<TorrentSearch.Result> {
                queries += query
                return listOf(TorrentSearch.Result(query, "a".repeat(40), 10L, 3, "RuTracker"))
            }
            override suspend fun prepare(topic: String) = error("No files requested")
        }
        try {
            val state = TrackerSearchController(this, { "" }, {}, {})
            state.selectTracker(true, "all")
            state.open("Daft Punk")
            assertTrue(queries.isEmpty())
            state.search()
            assertTrue(state.loginRequired)
            assertTrue(queries.isEmpty())
            signedIn = true
            state.retryAfterLogin()
            yield()
            assertEquals(listOf("Daft Punk"), queries)
            assertEquals("Daft Punk", state.results.single().title)
            state.edit("Justice")
            assertTrue(state.results.isEmpty())
            state.search()
            state.close()
            yield()
            assertFalse(state.searching)
            assertFalse(state.isOpen)
            assertTrue(state.results.isEmpty())
        } finally {
            Trackers.direct = old
        }
    }
}

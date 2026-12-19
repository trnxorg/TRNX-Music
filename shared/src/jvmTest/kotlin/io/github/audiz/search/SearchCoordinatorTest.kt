package io.github.audiz.search

import io.github.audiz.api.ApiSessionContext
import io.github.audiz.api.CatalogRepository
import io.github.audiz.local.LocalMediaManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.*
import kotlin.test.*

class SearchCoordinatorTest {
    private fun coordinator(client: HttpClient, launchSearch: (suspend CoroutineScope.() -> Unit) -> Job) =
        SearchCoordinator(
            registerCatalogTracks = { fail("unexpected external catalogue") },
            repository = CatalogRepository(ApiSessionContext(client)),
            localMediaManager = LocalMediaManager(),
            launchSafe = launchSearch,
            getMusicStoragePath = { "" },
            getAccessToken = { "" },
            getLocalPlaylistsSnapshot = { emptyList() },
            getUserPlaylistsSnapshot = { emptyList() },
            getUserPlaylistTrackIdsSnapshot = { emptyMap() },
            onPlayExternalTrackId = { fail("unexpected direct playback") },
            onError = { assertNull(it) },
            onSearchCleared = {},
        )

    @Test
    fun guestAllTabSearchesWithoutAnAccount() = runBlocking {
        var requests = 0
        val client = HttpClient(MockEngine { request ->
            requests++
            assertEquals("/search", request.url.encodedPath)
            assertEquals("all", request.url.parameters["type"])
            assertEquals("Daft Punk", request.url.parameters["text"])
            respond("""{"result":{"tracks":{"results":[{"id":"100","title":"Around the World","durationMs":429000}]}}}""")
        })
        try {
            lateinit var job: Job
            val search = coordinator(client) { action -> launch(block = action).also { job = it } }
            search.searchQuery = "  Daft Punk  "
            search.performSearch(SearchTarget())
            job.join()
            assertEquals(1, requests)
            assertEquals("100", search.searchResult?.items?.single()?.track?.id)
            assertNull(search.activeSearchQuery)
        } finally {
            client.close()
        }
    }

    @Test
    fun localSearchDoesNotSendQueriesOrNumericLinksToTheNetwork() = runBlocking {
        var requests = 0
        val client = HttpClient(MockEngine {
            requests++
            fail("unexpected network request")
        })
        try {
            lateinit var job: Job
            val search = coordinator(client) { action -> launch(block = action).also { job = it } }
            search.searchQuery = "123456"
            search.performSearch(SearchTarget(SearchSource.LOCAL))
            job.join()
            assertEquals(0, requests)
            assertEquals("123456", search.searchResult?.query)
            assertNull(search.activeSearchQuery)
        } finally {
            client.close()
        }
    }

    @Test
    fun switchingToSpotifyCancelsPendingSearchWithoutAnotherCatalogRequest() {
        val client = HttpClient(MockEngine { fail("unexpected network request") })
        val pending = Job()
        var jobs = 0
        try {
            val search = coordinator(client) { jobs++; pending }
            search.searchQuery = "  Daft Punk  "
            search.performSearch(SearchTarget(SearchSource.SOUNDCLOUD))
            assertEquals("Daft Punk", search.activeSearchQuery)
            search.performSearch(SearchTarget(SearchSource.SPOTIFY))
            assertTrue(pending.isCancelled)
            assertEquals(1, jobs)
            assertEquals("Daft Punk", search.spotifyQuery)
            assertNull(search.searchResult)
            search.clearSearch()
            assertNull(search.spotifyQuery)
        } finally {
            pending.cancel()
            client.close()
        }
    }
}

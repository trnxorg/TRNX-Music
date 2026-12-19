package io.github.audiz.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.fail
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogSearchTest {
    @Test
    fun externalTracksAndLocalFilesAreNeverPostedToYandex() = runBlocking {
        var requests = 0
        val http = HttpClient(MockEngine {
            requests++
            fail("unexpected network request")
        })
        try {
            val ids = listOf("yt:abCDEfG1245", "ytm:abCDEfG1246", "sc:1", "dz:2",
                "spotify:track:0123456789ABCDEFGHIJKL", "local:/Music/file.mp3", "C:/Music/file.mp3")
            assertTrue(SearchClient(ApiSessionContext(http)).getTracksDetails(ids).result.orEmpty().isEmpty())
            assertEquals(0, requests)
        } finally {
            http.close()
        }
    }

    @Test
    fun guestSearchUsesOneRequestForAllCategories() = runBlocking {
        var requests = 0
        val http = HttpClient(MockEngine { request ->
            requests++
            assertNull(request.headers[HttpHeaders.Authorization])
            assertEquals("/search", request.url.encodedPath)
            assertEquals("all", request.url.parameters["type"])
            assertEquals("Daft Punk", request.url.parameters["text"])
            respond("""{"result":{
                "tracks":{"results":[null, {"id":"bad"}, {"id":"1","title":"One More Time","durationMs":1000}]},
                "artists":[{"id":"2","name":"Daft Punk"}],
                "albums":{"results":[{"id":3,"title":"Discovery","trackCount":14}]},
                "playlists":{"results":[{"uid":4,"title":"Mix","trackCount":1}]}
            }}""")
        })
        try {
            val rows = SearchClient(ApiSessionContext(http)).searchFull("Daft Punk", "all")
            assertEquals(1, requests)
            assertEquals(listOf("artist", "track", "album", "playlist"), rows.map { it.type })
            assertEquals("1", rows[1].track?.id)
        } finally {
            http.close()
        }
    }

    @Test
    fun aServiceErrorDoesNotMasqueradeAsEmptyResults() = runBlocking {
        val http = HttpClient(MockEngine { respond("blocked", HttpStatusCode.Forbidden) })
        try {
            val error = assertFailsWith<IllegalStateException> {
                SearchClient(ApiSessionContext(http)).searchFull("Daft Punk", "all")
            }
            assertTrue("403" in error.message.orEmpty())
        } finally {
            http.close()
        }
    }
}

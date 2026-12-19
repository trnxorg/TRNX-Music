package io.github.audiz.fckcensor

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class YtmRadioTest {
    @Test
    fun retriesEmptyResponseAndRemembersWorkingProfileOnlyForThatClient() = runBlocking {
        val calls = mutableListOf<String?>()
        val engine = MockEngine { request ->
            assertNull(request.headers[HttpHeaders.Cookie])
            assertNull(request.headers[HttpHeaders.Authorization])
            val profile = request.headers["X-YouTube-Client-Name"]
            calls += profile
            when (profile) {
                "1" -> respond("{}")
                "67" -> respond("Unavailable", HttpStatusCode.ServiceUnavailable)
                else -> respond("""{"playlistPanelVideoRenderer":{
                    "videoId":"aB0123DEfg4","title":{"runs":[{"text":"Track"}]},
                    "shortBylineText":{"runs":[{"text":"Artist"}]}
                }}""")
            }
        }
        val client = HttpClient(engine)
        try {
            val seed = "00112233445"
            assertEquals("aB0123DEfg4", YtmRadio.load(client, seed)?.single()?.videoId)
            assertNotNull(YtmRadio.load(client, seed))
            assertEquals(listOf("1", "67", "5", "5"), calls.toList())
            calls.clear()
            assertNotNull(YtmRadio.load(client, seed, remember = false))
            assertEquals(listOf("1", "67", "5"), calls.toList())
            YtmRadio.reset()
            calls.clear()
            assertNotNull(YtmRadio.load(client, seed))
            assertEquals("1", calls.first())
        } finally {
            YtmRadio.reset()
            client.close()
            engine.close()
        }
    }
}

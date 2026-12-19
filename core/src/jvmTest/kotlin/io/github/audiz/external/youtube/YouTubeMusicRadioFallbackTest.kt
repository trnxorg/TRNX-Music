package io.github.audiz.external.youtube

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class YouTubeMusicRadioFallbackTest {

    @Test
    fun radioPrefersWebRemembersWinnerOmitsVisitorDataAndResetsOnProxyChange() = runBlocking {
        val sampleTrackJson = """
            {
              "responseContext": { "visitorData": "stale-visitor-token" },
              "contents": {
                "playlistPanelVideoRenderer": {
                  "videoId": "abc12345678",
                  "title": { "simpleText": "Next Song" },
                  "longBylineText": { "runs": [ { "text": "Artist Name" } ] },
                  "lengthText": { "simpleText": "3:00" }
                }
              }
            }
        """.trimIndent()
        val calls = mutableListOf<String>()
        val sawVisitorHeader = mutableListOf<Boolean>()
        val sawVisitorBody = mutableListOf<Boolean>()
        var failWebWith403 = true
        var returnEmptyForAll = false

        val httpClient = HttpClient(OkHttp) {
            engine {
                config {
                    addInterceptor { chain ->
                        val req = chain.request()
                        val clientNum = req.header("X-YouTube-Client-Name").orEmpty()
                        calls.add(clientNum)
                        sawVisitorHeader.add(req.header("X-Goog-Visitor-Id") != null)
                        val bodyBuf = Buffer()
                        req.body?.writeTo(bodyBuf)
                        sawVisitorBody.add("visitorData" in bodyBuf.readUtf8())

                        val (code, body) = when {
                            returnEmptyForAll -> 200 to """{"responseContext":{},"contents":{}}"""
                            clientNum == "1" && failWebWith403 -> 403 to "<title>Sorry...</title>"
                            else -> 200 to sampleTrackJson
                        }
                        val contentType = if (body.startsWith("{")) "application/json" else "text/html"
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message(if (code == 200) "OK" else "Forbidden")
                            .body(body.toResponseBody(contentType.toMediaType()))
                            .build()
                    }
                }
            }
        }

        try {
            val client = YouTubeMusicClient(getHttpClient = { httpClient })
            assertEquals(
                listOf(
                    YouTubeMusicClient.RadioClientKind.WEB,
                    YouTubeMusicClient.RadioClientKind.WEB_REMIX,
                    YouTubeMusicClient.RadioClientKind.IOS,
                ),
                client.currentRadioClientOrder(),
            )

            val first = client.getRadioTracks("seed0000001", limit = 5)
            assertEquals(1, first.size)
            assertEquals(listOf("1", "67"), calls)
            assertEquals(YouTubeMusicClient.RadioClientKind.WEB_REMIX, client.currentRadioClientOrder().first())

            calls.clear()
            val second = client.getRadioTracks("seed0000002", limit = 5)
            assertEquals(1, second.size)
            assertEquals(listOf("67"), calls)
            assertTrue(sawVisitorHeader.none { it })
            assertTrue(sawVisitorBody.none { it })

            client.onProxyChanged()
            assertEquals(YouTubeMusicClient.RadioClientKind.WEB, client.currentRadioClientOrder().first())

            calls.clear()
            failWebWith403 = false
            returnEmptyForAll = true
            val error = assertFailsWith<Exception> {
                client.getRadioTracks("seed0000003", limit = 5)
            }
            val msg = error.message.orEmpty()
            assertEquals(listOf("1", "67", "5"), calls)
            assertTrue("WEB: HTTP 200 (0 треков" in msg, "Expected WEB empty-200 detail in: $msg")
            assertTrue("WEB_REMIX: HTTP 200 (0 треков" in msg, "Expected WEB_REMIX empty-200 detail in: $msg")
            assertTrue("IOS: HTTP 200 (0 треков" in msg, "Expected IOS empty-200 detail in: $msg")
        } finally {
            httpClient.close()
        }
    }
}

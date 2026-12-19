package io.github.audiz.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlusStatusTest {
    private fun status(fields: String) = parsePlusStatus(Json.parseToJsonElement(
        """{"result":{"account":{"uid":"42","now":"2026-12-19T13:00:00+03:00"},$fields}}"""
    ))

    @Test
    fun explicitPlusFlagAndMissingDataAreDifferent() {
        assertEquals(PlusStatus.ACTIVE, status(""""plus":{"hasPlus":true}"""))
        assertEquals(PlusStatus.INACTIVE, status(""""plus":{"hasPlus":false}"""))
        assertEquals(PlusStatus.UNKNOWN, status(""""plus":null"""))
        assertEquals(PlusStatus.UNKNOWN, status(""""plus":{"hasPlus":"unexpected"}"""))
        assertEquals(PlusStatus.UNKNOWN, parsePlusStatus(Json.parseToJsonElement(
            """{"result":{"account":{"uid":0},"plus":{"hasPlus":false}}}"""
        )))
    }

    @Test
    fun currentPlusProductIsRecognizedForPayerAndMember() {
        val product = """{"product":{"plus":true,"familySub":true},"finished":false,"expires":"2026-12-19T10:01:00Z"}"""
        assertEquals(PlusStatus.ACTIVE, status(""""subscription":{"autoRenewable":[$product]}"""))
        assertEquals(PlusStatus.ACTIVE, status(
            """"plus":{"hasPlus":false},"subscription":{"familyAutoRenewable":[null,{},$product]}"""
        ))
    }

    @Test
    fun pastTrialsAndFamilyMembershipAreNotProofOfPlus() {
        assertEquals(PlusStatus.UNKNOWN, status(
            """"subscription":{"canStartTrial":true,"hadAnySubscription":true,"familyAutoRenewable":[
                {"masterInfo":{},"expires":"2027-01-01T00:00:00Z"},
                {"product":{"plus":false,"familySub":true},"expires":"2027-01-01T00:00:00Z"},
                {"product":{"plus":true},"expires":"2026-12-19T10:00:00Z"},
                {"product":{"plus":true},"expires":"2027-01-01T00:00:00Z","finished":true},
                {"product":{"plus":true},"expires":"bad date"}
            ]}"""
        ))
    }

    @Test
    fun musicRightsDoNotEstablishAPaidPlan() {
        assertEquals(PlusStatus.FULL_TRACKS, status(
            """"plus":{"hasPlus":false},"permissions":{"values":["play-full-tracks"],"until":"2027-01-01T00:00:00Z"}"""
        ))
        assertEquals(PlusStatus.UNKNOWN, status(
            """"permissions":{"default":["play-full-tracks"],"values":["play-radio-full-tracks"]}"""
        ))
        assertEquals(PlusStatus.UNKNOWN, status(
            """"permissions":{"values":["play-full-tracks"],"until":"2026-01-01T00:00:00Z"}"""
        ))
    }

    @Test
    fun connectionAndSessionFailuresDoNotBecomeInactive() = runBlocking {
        var calls = 0
        val client = HttpClient(MockEngine { request ->
            assertEquals("/account/status", request.url.encodedPath)
            assertEquals("OAuth test", request.headers[HttpHeaders.Authorization])
            when (++calls) {
                1 -> respond("", HttpStatusCode.Unauthorized)
                2 -> respond("", HttpStatusCode.Forbidden)
                3 -> respond("", HttpStatusCode.ServiceUnavailable)
                4 -> respond("<html>")
                5 -> error("offline")
                6 -> respond("""{"result":{"account":{"uid":1},"plus":{"hasPlus":true}}}""")
                else -> throw CancellationException("cancelled")
            }
        })
        try {
            val api = ApiSessionContext(client)
            assertEquals(PlusStatus.SIGN_IN_REQUIRED, api.getAccountPlusInfo())
            assertEquals(0, calls)
            api.updateAccessToken("test")
            assertEquals(PlusStatus.SIGN_IN_REQUIRED, api.getAccountPlusInfo())
            repeat(4) { assertEquals(PlusStatus.UNAVAILABLE, api.getAccountPlusInfo()) }
            assertEquals(PlusStatus.ACTIVE, api.getAccountPlusInfo())
            assertFailsWith<CancellationException> { api.getAccountPlusInfo() }
            assertEquals(7, calls)
        } finally {
            client.close()
        }
    }
}

package io.github.audiz.search

import kotlin.test.*

class SpotifyAccountTest {
    @Test fun previousInstallHasNoAssumedStatus() {
        assertNull(SpotifyAccount.restore(null))
        assertNull(SpotifyAccount.restore(""))
        assertNull(SpotifyAccount.restore("invalid"))
    }

    @Test fun confirmedStatusSurvivesRestart() {
        for (status in SpotifyAccount.entries) {
            assertEquals(status, SpotifyAccount.restore(status.name))
        }
    }

    @Test fun browsingKeepsAnExistingPlanUntilSignOut() {
        for (plan in listOf(SpotifyAccount.FREE, SpotifyAccount.PREMIUM)) {
            assertEquals(plan, SpotifyAccount.fromSession(true, plan))
            val signedOut = SpotifyAccount.fromSession(false, plan)
            assertEquals(SpotifyAccount.SIGNED_OUT, signedOut)
            assertNull(SpotifyAccount.fromSession(true, signedOut).plan)
        }
        assertEquals(SpotifyAccount.CONNECTED, SpotifyAccount.fromSession(true, null))
    }
}

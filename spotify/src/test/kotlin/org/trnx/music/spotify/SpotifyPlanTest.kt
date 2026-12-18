package org.trnx.music.spotify

import org.junit.Assert.assertEquals
import org.junit.Test

class SpotifyPlanTest {
    @Test fun recognizesAccountHeadingInBothObservedLocales() {
        for (text in listOf("Spotify Free", "Gratis Spotify-account", " spotify  FREE "))
            assertEquals(SpotifyPlan.FREE, SpotifyPlan.parse(text))
    }

    @Test fun recognizesExplicitPremiumPlans() {
        for (text in listOf("Premium", "Spotify Premium", "Premium Individual", "Premium Duo",
            "Premium Family", "Premium Student"))
            assertEquals(SpotifyPlan.PREMIUM, SpotifyPlan.parse(text))
    }

    @Test fun ignoresUpsellsAndMissingInformation() {
        for (text in listOf("", "Get Premium", "Premium 1 month free", "Try Spotify Premium",
            "Premium plans", "Upgrade to Premium", "Manage your plan", "Sign in"))
            assertEquals(SpotifyPlan.UNKNOWN, SpotifyPlan.parse(text))
    }
}

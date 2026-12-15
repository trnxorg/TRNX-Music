package io.github.audiz.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class InitialInterfaceModeTest {
    @Test
    fun newAndroidInstallsUseHandheld() {
        assertEquals("handheld", initialInterfaceMode(null, android = true))
        assertEquals("handheld", initialInterfaceMode("unknown", android = true))
        assertEquals("mobile", initialInterfaceMode(null, android = false))
    }

    @Test
    fun respectsManualSelectionOnNextLaunch() {
        assertEquals(setOf("mobile", "desktop", "car", "handheld"), interfaceModes.keys)
        for (mode in interfaceModes.keys) {
            assertEquals(mode, initialInterfaceMode(mode, android = true))
        }
    }

    @Test
    fun queueUsesThePanelInBothPlayerLayouts() {
        assertTrue(hasPlayerPanel("car"))
        assertTrue(hasPlayerPanel("handheld"))
        assertFalse(hasPlayerPanel("mobile"))
        assertFalse(hasPlayerPanel("desktop"))
    }

    @Test
    fun onlyHandheldHidesTheDuplicateCoverByDefault() {
        assertFalse(homeBackdropEnabled("handheld", null))
        assertTrue(homeBackdropEnabled("car", null))
        assertTrue(homeBackdropEnabled("mobile", null))
        assertTrue(homeBackdropEnabled("desktop", null))
    }

    @Test
    fun handheldAndRegularLayoutsKeepIndependentChoices() {
        assertNotEquals(homeBackdropKey("handheld"), homeBackdropKey("mobile"))
        assertEquals(homeBackdropKey("desktop"), homeBackdropKey("mobile"))
        val prefs = mapOf(homeBackdropKey("handheld") to "true", homeBackdropKey("mobile") to "false")
        fun enabled(mode: String) = homeBackdropEnabled(mode, prefs[homeBackdropKey(mode)])
        assertTrue(enabled("handheld"))
        assertFalse(enabled("car"))
        assertFalse(enabled("mobile"))
        assertFalse(enabled("desktop"))
    }
}

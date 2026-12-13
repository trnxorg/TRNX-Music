package io.github.audiz.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class InitialInterfaceModeTest {
    @Test
    fun newAndroidInstallsUseHandheld() {
        assertEquals("car", initialInterfaceMode(null, android = true))
        assertEquals("car", initialInterfaceMode("unknown", android = true))
        assertEquals("mobile", initialInterfaceMode(null, android = false))
    }

    @Test
    fun respectsManualSelectionOnNextLaunch() {
        for (mode in listOf("mobile", "desktop", "car")) {
            assertEquals(mode, initialInterfaceMode(mode, android = true))
        }
    }

    @Test
    fun onlyHandheldHidesTheDuplicateCoverByDefault() {
        assertFalse(homeBackdropEnabled("car", null))
        assertTrue(homeBackdropEnabled("mobile", null))
        assertTrue(homeBackdropEnabled("desktop", null))
    }

    @Test
    fun handheldAndRegularLayoutsKeepIndependentChoices() {
        assertNotEquals(homeBackdropKey("car"), homeBackdropKey("mobile"))
        assertEquals(homeBackdropKey("desktop"), homeBackdropKey("mobile"))
        val prefs = mapOf(homeBackdropKey("car") to "true", homeBackdropKey("mobile") to "false")
        fun enabled(mode: String) = homeBackdropEnabled(mode, prefs[homeBackdropKey(mode)])
        assertTrue(enabled("car"))
        assertFalse(enabled("mobile"))
        assertFalse(enabled("desktop"))
    }
}

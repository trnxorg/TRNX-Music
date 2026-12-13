package io.github.audiz.settings

import kotlin.test.Test
import kotlin.test.assertEquals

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
}

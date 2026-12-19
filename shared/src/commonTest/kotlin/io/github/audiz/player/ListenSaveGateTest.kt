package io.github.audiz.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ListenSaveGateTest {
    @Test
    fun requiresConfirmedPlaybackAndARealDuration() {
        val gate = ListenSaveGate()
        assertFalse(gate.claim("a", 999, 1000))
        gate.start("a")
        assertFalse(gate.claim("a", 999, 0))
        assertFalse(gate.claim("preloaded", 999, 1000))
        assertFalse(gate.claim("a", 799, 1000))
        assertTrue(gate.claim("a", 800, 1000))
        assertFalse(gate.claim("a", 1000, 1000))
    }

    @Test
    fun switchingTracksRejectsLateCompletionAndDoesNotRoundDown() {
        val gate = ListenSaveGate()
        gate.start("a")
        gate.start("b")
        assertFalse(gate.claim("a", 1000, 1000))
        assertFalse(gate.claim("b", 800, 1001))
        assertTrue(gate.claim("b", 801, 1001))
    }

    @Test
    fun replacementOfSameTrackCannotInheritAnEarlierPlay() {
        val gate = ListenSaveGate()
        gate.start("1")
        gate.cancel()
        assertFalse(gate.claim("1", 900, 1000))
        gate.start("1")
        assertFalse(gate.claim("1", 40, 1000))
        assertTrue(gate.claim("1", 850, 1000))
    }
}

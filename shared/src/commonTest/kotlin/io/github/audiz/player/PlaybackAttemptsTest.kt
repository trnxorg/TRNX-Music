package io.github.audiz.player

import kotlin.test.*

class PlaybackAttemptsTest {
    @Test fun staleErrorCannotInterruptANewSelectionOrResetItsRetryBudget() {
        val state = PlaybackAttempts()
        state.begin()
        val previous = state.generation
        assertTrue(state.claimError(previous))
        assertFalse(state.claimError(previous))
        assertTrue(state.retry(1))
        state.begin(retry = true)
        assertFalse(state.claimError(previous))
        assertFalse(state.retry(1))
        assertTrue(state.claimError(state.generation))
        state.finishError(previous)
        assertFalse(state.claimError(state.generation))
        state.begin()
        assertTrue(state.retry(1))
    }
}

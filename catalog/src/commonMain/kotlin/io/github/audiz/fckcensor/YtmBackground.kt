package io.github.audiz.fckcensor

import io.github.audiz.core.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Pause only automatic requests. A manual search, playback or proxy change can recover immediately. */
class YtmBackgroundGate(private val now: () -> Long = ::currentTimeMillis) {
    private data class State(val generation: Int = 0, val failures: Int = 0, val retryAt: Long = 0L)
    private val state = MutableStateFlow(State())

    val generation: Int get() = state.value.generation
    val available: Boolean get() = now() >= state.value.retryAt

    fun reset() = state.update { State(it.generation + 1) }

    fun report(generation: Int, status: Int) {
        state.update { old ->
            when {
                generation != old.generation -> old
                status in 200..299 -> State(generation)
                status == 429 -> State(generation, 2, now() + 8 * 60_000L)
                status == 0 || status in 500..599 -> {
                    val count = (old.failures + 1).coerceAtMost(2)
                    State(generation, count, if (count >= 2) now() + 60_000L else 0L)
                }
                else -> old
            }
        }
    }
}

val ytmBackground = YtmBackgroundGate()

package io.github.audiz.trnx

import io.github.audiz.fckcensor.YoutubeFailure
import io.github.audiz.fckcensor.YoutubeRecovery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.test.*

class YoutubeRecoveryTest {
    @Test
    fun onlyExplicitConsentRetriesOnce() = runBlocking {
        var attempts = 0
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            YoutubeRecovery.prompt.filterNotNull().first().answer(true)
        }
        val value = YoutubeRecovery.attempt("Поиск", { throw YoutubeFailure("test", "test") }) {
            attempts++
            123
        }
        collector.join()
        assertEquals(123, value)
        assertEquals(1, attempts)
        assertNull(YoutubeRecovery.prompt.value)
    }

    @Test
    fun noAutomaticFallbackOnEmptyResultsOrBackgroundError() = runBlocking {
        val empty = YoutubeRecovery.attempt("Поиск", { emptyList<String>() }) { error("unexpected") }
        assertTrue(empty.isEmpty())
        assertFailsWith<YoutubeFailure> {
            YoutubeRecovery.attempt("Поиск", { throw YoutubeFailure("test", "test") }) { error("unexpected") }
        }
        assertNull(YoutubeRecovery.prompt.value)
    }

    @Test
    fun refusingDoesNotRetry() = runBlocking {
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            YoutubeRecovery.prompt.filterNotNull().first().answer(false)
        }
        assertFailsWith<YoutubeFailure> {
            YoutubeRecovery.attempt("Поиск", { throw YoutubeFailure("test", "test") }) { error("unexpected") }
        }
        collector.join()
        assertNull(YoutubeRecovery.prompt.value)
    }
}

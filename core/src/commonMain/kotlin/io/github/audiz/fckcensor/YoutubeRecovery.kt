package io.github.audiz.fckcensor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

class YoutubeFailure(val code: String, message: String) : Exception(message)

/** Only foreground requests can ask. A decision belongs to this operation, never to the account. */
object YoutubeRecovery {
    class Prompt(val operation: String, val reason: String) {
        internal val choice = CompletableDeferred<Boolean>()
        fun answer(tryBuiltin: Boolean) { choice.complete(tryBuiltin) }
    }

    private val pending = MutableStateFlow<Prompt?>(null)
    val prompt = pending.asStateFlow()

    suspend fun <T> attempt(operation: String, run: suspend () -> T, alternative: suspend () -> T): T {
        try {
            return run()
        } catch (failure: YoutubeFailure) {
            if (pending.subscriptionCount.value == 0) throw failure
            val question = Prompt(operation, failure.message.orEmpty())
            // Concurrent album downloads cannot create a stack of prompts.
            if (!pending.compareAndSet(null, question)) throw failure
            val allowed = try {
                withTimeoutOrNull(45_000) { question.choice.await() } == true
            } finally {
                pending.compareAndSet(question, null)
            }
            if (!allowed) throw failure
            return withTimeoutOrNull(12_000) { alternative() }
                ?: throw YoutubeFailure("fallback", "InnerTube не ответил")
        }
    }
}

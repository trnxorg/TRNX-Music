package io.github.audiz.fckcensor

import io.github.audiz.core.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Short-lived CDN failures. Keep a working profile available for other videos and for a later retry. */
internal class YoutubeStreamHealth(private val now: () -> Long = ::currentTimeMillis) {
    private data class Rejection(val video: String, val url: String, val userAgent: String?, val until: Long)
    private val failed = MutableStateFlow(emptyList<Rejection>())

    fun reject(video: String, url: String, userAgent: String?) {
        val time = now()
        failed.update { old ->
            old.filter { it.until > time && it.url != url }.takeLast(15) +
                Rejection(video, url, userAgent, time + 60_000L)
        }
    }

    fun rejected(url: String): Boolean = failed.value.any { it.url == url && it.until > now() }

    // Different profiles may use the same UA. Deprioritize them only, never ban the whole family.
    fun delayed(video: String, userAgent: String): Boolean =
        failed.value.any { it.video == video && it.userAgent == userAgent && it.until > now() }

    fun clear() { failed.value = emptyList() }
}

internal val youtubeStreamHealth = YoutubeStreamHealth()

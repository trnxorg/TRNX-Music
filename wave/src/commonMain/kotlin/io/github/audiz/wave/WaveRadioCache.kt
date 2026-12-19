package io.github.audiz.wave

import io.github.audiz.models.FullTrackInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One cache per catalogue. Failed lookups are retryable, including cancellation during a load. */
class WaveRadioCache(
    private val now: () -> Long,
    private val generation: () -> Int,
    private val available: () -> Boolean,
) {
    private class Entries<V>(private val limit: Int, private val ttl: Long) {
        private val entries = linkedMapOf<String, Pair<Long, V>>()

        fun get(key: String, now: Long): V? {
            val (time, value) = entries[key] ?: return null
            if (now - time in 0 until ttl) return value
            entries.remove(key)
            return null
        }

        fun put(key: String, value: V, now: Long) {
            if (entries.size >= limit) entries.remove(entries.keys.first())
            entries[key] = now to value
        }

        fun clear() = entries.clear()
    }

    private val lock = Mutex()
    private val seeds = Entries<String>(128, 30 * 60_000L)
    private val radios = Entries<List<FullTrackInfo>>(64, 20 * 60_000L)
    private var epoch = generation()
    private var lastRequest: Long? = null

    private suspend fun canRequest(): Boolean {
        if (!available() || epoch != generation()) return false
        lastRequest?.let {
            val elapsed = now() - it
            if (elapsed in 0L..249L) delay(250L - elapsed)
        }
        if (!available() || epoch != generation()) return false
        lastRequest = now()
        return true
    }

    suspend fun get(
        key: String,
        knownId: String?,
        resolve: suspend () -> String?,
        load: suspend (String) -> List<FullTrackInfo>,
    ): WaveRadio? {
        val requested = generation()
        return lock.withLock {
            if (requested != generation()) return@withLock null
            if (epoch != requested) {
                epoch = requested
                seeds.clear()
                radios.clear()
                lastRequest = null
            }
            val id = knownId ?: seeds.get(key, now()) ?: run {
                if (!canRequest()) return@withLock null
                val matched = resolve() ?: return@withLock null
                if (epoch != generation()) return@withLock null
                seeds.put(key, matched, now())
                matched
            }
            radios.get(id, now())?.let { return@withLock WaveRadio(id, it, cached = true) }
            if (!canRequest()) return@withLock null
            val tracks = load(id).take(18)
            if (epoch != generation() || tracks.isEmpty()) return@withLock null
            radios.put(id, tracks, now())
            WaveRadio(id, tracks)
        }
    }
}

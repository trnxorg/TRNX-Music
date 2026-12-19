package io.github.audiz.player

/** Uses elapsed playback time, never a seek position or a preload. One claim per confirmed play. */
internal class ListenSaveGate {
    private var pending: String? = null

    fun start(trackId: String) {
        pending = trackId
    }

    fun cancel() {
        pending = null
    }

    fun claim(trackId: String, listenedMs: Long, durationMs: Long): Boolean {
        if (pending != trackId || durationMs <= 0L || listenedMs < durationMs - durationMs / 5L) return false
        pending = null
        return true
    }
}

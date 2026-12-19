package io.github.audiz.player

/** One retry budget per playback request. Media3 may start polling several times during a retry. */
internal class PlaybackAttempts {
    var generation = 0L
        private set
    private var retries = 0
    private var handlingError = false

    fun begin(retry: Boolean = false) {
        generation++
        handlingError = false
        if (!retry) retries = 0
    }

    fun retry(limit: Int): Boolean {
        if (retries >= limit) return false
        retries++
        return true
    }

    fun claimError(expected: Long): Boolean {
        if (expected != generation || handlingError) return false
        handlingError = true
        return true
    }

    fun finishError(expected: Long) {
        if (generation == expected) handlingError = false
    }
}

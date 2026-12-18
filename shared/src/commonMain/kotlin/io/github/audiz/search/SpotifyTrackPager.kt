package io.github.audiz.search

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One instance per search. Collections keep their own list and never advance this cursor. */
internal class SpotifyTrackPager(first: SpotifyPage) {
    var tracks by mutableStateOf(first.rows.filter { it.kind == "track" }.distinctBy { it.uri })
        private set
    var requested by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var next = first.nextTrackOffset

    // The mixed search often has just four songs. Fill the viewport once without waiting
    // for a swipe. Further pages still require navigation, even on a large display.
    fun fillViewport(lastVisible: Any?) {
        if (next == 0 && lastVisible == tracks.lastOrNull()?.uri) approach(lastVisible)
    }

    fun approach(key: Any?) {
        if (next == null || requested || failed || key == null) return
        // The list also contains headings, expanded groups and a footer. Only song IDs count.
        if (tracks.takeLast(3).any { it.uri == key }) requested = true
    }

    fun retry() {
        if (failed) {
            failed = false
            requested = true
        }
    }

    suspend fun load(fetch: suspend (Int) -> SpotifyPage) {
        if (!requested) return
        try {
            // A whole page may overlap the mixed results. Allow one further page, never a loop.
            repeat(2) {
                val offset = next ?: return
                val page = fetch(offset)
                currentCoroutineContext().ensureActive()
                val unique = tracks.mapTo(mutableSetOf()) { it.uri }
                val added = page.rows.filter { it.kind == "track" && unique.add(it.uri) }
                next = page.nextTrackOffset?.takeIf { it > offset }
                if (added.isNotEmpty()) {
                    tracks = tracks + added
                    return
                }
            }
            next = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            requested = false
        }
    }
}

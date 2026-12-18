package io.github.audiz.search

import androidx.compose.runtime.*
import io.github.audiz.player.PlayerUiState

/** Web-player rows carry real base62 identifiers and never enter the download queue. */
data class SpotifyRow(val kind: String, val id: String, val title: String, val subtitle: String,
                      val image: String?, val songIndex: Int? = null) {
    val uri get() = "spotify:$kind:$id"
}

/** Zero opens the Songs tab. Later offsets count the site's rows, including repeated IDs. */
data class SpotifyPage(val rows: List<SpotifyRow>, val nextTrackOffset: Int? = null)

interface SpotifyClient {
    suspend fun find(query: String, collection: SpotifyRow?, songOffset: Int? = null): SpotifyPage
    suspend fun select(query: String, collection: SpotifyRow?, row: SpotifyRow)
    fun checkAccount()
    fun login()
    fun logout()
    fun transport(action: String, position: Long = 0)
    fun releasePlayback()
    fun disable()
}

/** Last confirmed status for Settings. Never used to grant playback or identify a user. */
enum class SpotifyAccount(val plan: String? = null) {
    SIGNED_OUT, CONNECTED, FREE("Free"), PREMIUM("Premium");

    companion object {
        fun restore(saved: String?) = entries.firstOrNull { it.name == saved }

        // Search can confirm a session, but can't determine its plan.
        fun fromSession(loggedIn: Boolean, previous: SpotifyAccount?) = when {
            !loggedIn -> SIGNED_OUT
            previous == null || previous == SIGNED_OUT -> CONNECTED
            else -> previous
        }
    }
}

/** Optional Android integration. Keep the local queue intact while Spotify owns audio. */
object SpotifyEntry {
    val enabled: Boolean get() = SearchSource.SPOTIFY in MusicServices.current
    var client: SpotifyClient? by mutableStateOf(null)
    var account: SpotifyAccount? by mutableStateOf(null)
    val signedIn: Boolean? get() = account?.let { it != SpotifyAccount.SIGNED_OUT }
    val plan: String? get() = account?.plan
    var checking by mutableStateOf(false)
    var accountError: String? by mutableStateOf(null)
    var player by mutableStateOf<PlayerUiState?>(null)
    var controls by mutableStateOf(emptySet<String>())
    var message by mutableStateOf<String?>(null)
    var onSpotifyPlayback: (() -> Unit)? = null

    fun resetPlayer() {
        player = null
        controls = emptySet()
        message = null
    }
}

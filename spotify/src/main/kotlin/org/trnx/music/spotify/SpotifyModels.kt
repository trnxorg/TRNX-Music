package org.trnx.music.spotify

import org.json.JSONObject

enum class Transport { PLAY, PAUSE, PREVIOUS, NEXT, SEEK }

data class NowPlaying(
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val capabilities: Set<Transport> = emptySet(),
    val uri: String = "",
    val cover: String = "",
) {
    val toggle get() = if (playing) Transport.PAUSE else Transport.PLAY
}

interface SpotifyPlayback {
    fun command(action: Transport, position: Long = 0)
    fun release()
}

private val coverUrl = Regex("""https://(?:i\.scdn\.co|[a-z0-9-]+\.spotifycdn\.com)/image/[a-zA-Z0-9_-]+""")
fun spotifyArtwork(url: String): Boolean = coverUrl.matches(url)

internal fun JSONObject.toNowPlaying(): NowPlaying {
    val actions = optJSONArray("actions")
    val duration = optLong("duration").coerceAtLeast(0)
    val position = optLong("position").coerceAtLeast(0)
    return NowPlaying(
        title = optString("title").take(256), artist = optString("artist").take(256),
        playing = optBoolean("playing"),
        position = if (duration > 0) position.coerceAtMost(duration) else position,
        duration = duration,
        capabilities = Transport.entries.filterTo(mutableSetOf()) { action ->
            (action != Transport.SEEK || duration > 0) && actions != null &&
                (0 until actions.length()).any { actions.optString(it) == action.name }
        },
        uri = optString("uri").takeIf { it.matches(trackUri) }.orEmpty(),
        cover = optString("cover").takeIf(::spotifyArtwork).orEmpty(),
    )
}

private val trackUri = Regex("spotify:track:[A-Za-z0-9]{22}")

internal object SpotifyLinks {
    private val uri = Regex("""spotify:(track|album|artist|playlist):([a-zA-Z0-9]{22})""")
    private val url = Regex("""https://open\.spotify\.com/(?:intl-[a-zA-Z-]+/)?(track|album|artist|playlist)/([a-zA-Z0-9]{22})/?(?:[?#].*)?""")
    fun forSearch(raw: String): String {
        val query = raw.trim()
        val match = uri.matchEntire(query) ?: url.matchEntire(query)
        val route = when {
            match != null -> match.groupValues[1] + "/" + match.groupValues[2]
            query.isEmpty() -> "search"
            else -> "search/results/" + java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        }
        return "https://open.spotify.com/$route"
    }
}

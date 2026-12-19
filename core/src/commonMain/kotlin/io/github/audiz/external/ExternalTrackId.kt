package io.github.audiz.external

/** All non-Yandex catalogue IDs, including aliases used in earlier local playlists. */
fun isExternalTrackId(trackId: String?): Boolean = when (trackId?.removePrefix("local:")?.substringBefore(':', "")) {
    "yt", "ytm", "sc", "dz", "spotify", "torrent" -> true
    else -> false
}

/** A radio origin uses yt: for both YouTube aliases. Never split a path or a Spotify URI. */
fun normalizeCanonicalTrackId(raw: String): String {
    val id = raw.trim()
    val prefix = id.substringBefore(':')
    return when {
        prefix.toLongOrNull()?.let { it > 0L } == true -> prefix
        id.startsWith("ytm:") || id.startsWith("yt:") -> "yt:" + id.substringAfter(':').removeSuffix(":0")
        else -> id
    }
}

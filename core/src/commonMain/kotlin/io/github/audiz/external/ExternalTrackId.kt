package io.github.audiz.external

/** All non-Yandex catalogue IDs, including aliases used in earlier local playlists. */
fun isExternalTrackId(trackId: String?): Boolean = when (trackId?.removePrefix("local:")?.substringBefore(':', "")) {
    "yt", "ytm", "sc", "dz", "spotify", "torrent" -> true
    else -> false
}

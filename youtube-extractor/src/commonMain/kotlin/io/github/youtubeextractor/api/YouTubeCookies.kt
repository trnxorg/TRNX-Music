package io.github.youtubeextractor.api

import io.github.youtubeextractor.innertube.YouTubeCookieAuth

data class ParsedYouTubeCookies(
    val cookieHeader: String,
    val count: Int,
    val hasAuthToken: Boolean,
)

fun parseYouTubeCookies(rawInput: String?): ParsedYouTubeCookies? {
    val session = YouTubeCookieAuth.parse(rawInput) ?: return null
    return ParsedYouTubeCookies(
        cookieHeader = session.cookieHeader,
        count = session.count,
        hasAuthToken = !session.sapisid.isNullOrBlank(),
    )
}

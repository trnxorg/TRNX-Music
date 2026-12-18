package io.github.audiz.external.youtube

import io.github.youtubeextractor.api.parseYouTubeCookies

data class YouTubeCookieImportResult(
    val cookieHeader: String,
    val count: Int,
    val hasAuthToken: Boolean,
)

fun parseYouTubeCookiesContent(rawInput: String?): YouTubeCookieImportResult? {
    val parsed = parseYouTubeCookies(rawInput) ?: return null
    return YouTubeCookieImportResult(
        cookieHeader = parsed.cookieHeader,
        count = parsed.count,
        hasAuthToken = parsed.hasAuthToken,
    )
}

package io.github.audiz.likes

import io.github.audiz.player.LocalTrackResolver

private val NUMERIC_SUFFIX_REGEX = Regex("""\s*\[\d+]\s*$""")
private val TOPIC_SUFFIX_REGEX = Regex("""\s*-\s*Topic\s*$""", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("""\s+""")

fun normalizeTrackTastePart(value: String): String {
    var result = value.trim()
    if (result.isEmpty()) return ""
    result = result.replace(NUMERIC_SUFFIX_REGEX, "")
    result = result.replace(TOPIC_SUFFIX_REGEX, "")
    return buildString(result.length) {
        for (ch in result) {
            append(
                when (ch) {
                    'ё', 'Ё' -> 'е'
                    '’', '‘', '`', '´' -> '\''
                    '«', '»', '“', '”' -> '"'
                    '—', '–', '−' -> '-'
                    else -> ch.lowercaseChar()
                }
            )
        }
    }.trim().replace(WHITESPACE_REGEX, " ")
}

fun buildCanonicalTrackTasteKey(
    artist: String,
    title: String,
    version: String? = null,
): String {
    val displayTitle = LocalTrackResolver.formatTrackTitle(title, version)
    val normArtist = normalizeTrackTastePart(artist)
    val normTitle = normalizeTrackTastePart(displayTitle)
    return "$normArtist::$normTitle"
}

/**
 * Набор ключей сопоставления по первому и полному списку артистов с учётом `version`
 * (чтобы `Track` и `Track (Remix)` не пересекались, но совпали с локальным/внешним треком).
 */
fun buildTrackTasteLookupKeys(
    artist: String,
    title: String,
    artists: List<String> = emptyList(),
    version: String? = null,
): List<String> {
    val normTitle = normalizeTrackTastePart(LocalTrackResolver.formatTrackTitle(title, version))
    if (normTitle.isBlank()) return emptyList()

    val artistCandidates = LinkedHashSet<String>()
    val cleanJoined = artist.trim()
    if (cleanJoined.isNotBlank()) artistCandidates.add(cleanJoined)
    for (name in artists) {
        val clean = name.trim()
        if (clean.isNotBlank()) artistCandidates.add(clean)
    }
    if (artists.size > 1) {
        artistCandidates.add(artists.joinToString(", ") { it.trim() })
    }
    if (artistCandidates.isEmpty()) {
        artistCandidates.add("")
    }

    return artistCandidates.map { candidateArtist ->
        "${normalizeTrackTastePart(candidateArtist)}::$normTitle"
    }.distinct()
}

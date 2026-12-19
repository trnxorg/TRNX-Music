package io.github.audiz.likes

import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.external.normalizeCanonicalTrackId

/**
 * Каноническая ссылка на трек в конкретном сервисе (`ym`, `yt`, `sc`, и любых будущих провайдеров).
 */
data class ProviderTrackRef(
    val provider: String,
    val id: String,
) {
    val qualified: String get() = "$provider:$id"
}

const val PROVIDER_YANDEX = "ym"
const val PROVIDER_YOUTUBE = "yt"
const val PROVIDER_SOUNDCLOUD = "sc"

data class LikedTrackEntry(
    val key: String,
    val artist: String = "",
    val title: String,
    val version: String? = null,
    val album: String? = null,
    val year: Int? = null,
    val genre: String? = null,
    val durationMs: Long = 0L,
    val coverUri: String? = null,
    // Открытая карта ID по коду провайдера ("ym", "yt", "sc", "vk" и т.д.) для кросс-сервисной привязки без миграции схемы.
    val sourceIds: Map<String, String> = emptyMap(),
    val likedAt: Long = 0L,
    val original: FullTrackInfo? = null,
)

private val NUMERIC_SUFFIX_REGEX = Regex("""\s*\[\d+]\s*$""")
private val TOPIC_SUFFIX_REGEX = Regex("""\s*-\s*Topic\s*$""", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("""\s+""")

fun parseProviderTrackRef(rawTrackId: String?): ProviderTrackRef? {
    val id = rawTrackId?.let(::normalizeCanonicalTrackId) ?: return null
    if (isLocalTrackId(id) || '/' in id || '\\' in id) return null
    if (id.toLongOrNull()?.let { it > 0L } == true) return ProviderTrackRef(PROVIDER_YANDEX, id)
    val source = id.substringBefore(':', "")
    val key = id.substringAfter(':', "")
    if (source.isBlank() || key.isBlank() || source == "liked" || source == "local") return null
    if (source == PROVIDER_YOUTUBE && ':' in key) return null
    return ProviderTrackRef(source, key)
}

fun formatTrackTitle(title: String, version: String? = null): String {
    val name = title.trim()
    val suffix = version?.trim()?.takeIf(String::isNotBlank) ?: return name
    if (name.contains("($suffix)", ignoreCase = true) || name.endsWith(" $suffix", ignoreCase = true)) return name
    return "$name ($suffix)"
}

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
    val displayTitle = formatTrackTitle(title, version)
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
    val normTitle = normalizeTrackTastePart(formatTrackTitle(title, version))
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

fun FullTrackInfo.toLikedTrackEntry(likedAt: Long = 0L): LikedTrackEntry {
    val artistNames = artists.map { it.name.trim() }.filter { it.isNotEmpty() }
    val joinedArtists = artistNames.joinToString(", ")
    val cleanTitle = title.replace(NUMERIC_SUFFIX_REGEX, "").trim().ifBlank { title.trim() }
    val primaryKey = buildCanonicalTrackTasteKey(
        artist = artistNames.firstOrNull().orEmpty().ifBlank { joinedArtists },
        title = cleanTitle,
        version = version,
    )

    // A replacement or local file must never assume the identity of a different catalogue.
    val ref = parseProviderTrackRef(id)
    val collectedIds = if (ref != null) mapOf(ref.provider to ref.id) else emptyMap()

    val primaryAlbum = albums.firstOrNull()
    return LikedTrackEntry(
        key = primaryKey,
        artist = joinedArtists,
        title = cleanTitle,
        version = version?.trim()?.takeIf { it.isNotEmpty() },
        album = primaryAlbum?.title?.trim()?.takeIf { it.isNotEmpty() },
        year = primaryAlbum?.year?.takeIf { it > 0 },
        genre = primaryAlbum?.genre?.trim()?.takeIf { it.isNotEmpty() },
        durationMs = durationMs.coerceAtLeast(0L),
        coverUri = coverUri?.trim()?.takeIf { it.isNotEmpty() },
        sourceIds = collectedIds,
        likedAt = likedAt,
        original = this,
    )
}

fun LikedTrackEntry.toPlaybackTrackInfo(localFilePath: String? = null): FullTrackInfo {
    if (localFilePath == null && original != null) return original
    val ymId = sourceIds[PROVIDER_YANDEX]
    val firstExternal = sourceIds.entries.firstOrNull { it.key != PROVIDER_YANDEX }
    val resolvedId = when {
        !ymId.isNullOrBlank() -> ymId
        firstExternal != null -> "${firstExternal.key}:${firstExternal.value}"
        !localFilePath.isNullOrBlank() -> "local:$localFilePath"
        else -> "liked:$key"
    }
    val resolvedRealId = when {
        !localFilePath.isNullOrBlank() -> localFilePath
        else -> null
    }
    val artistList = artist.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { FullArtistInfo(id = 0L, name = it) }
    val albumList = if (!album.isNullOrBlank() || year != null || !genre.isNullOrBlank()) {
        listOf(
            FullAlbumInfo(
                id = 0L,
                title = album.orEmpty(),
                year = year,
                genre = genre,
            )
        )
    } else emptyList()

    return FullTrackInfo(
        id = resolvedId,
        realId = resolvedRealId,
        title = title,
        version = version,
        available = true,
        durationMs = durationMs,
        artists = artistList,
        albums = albumList,
        coverUri = coverUri,
    )
}

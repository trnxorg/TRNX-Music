package io.github.audiz.api

import io.github.audiz.models.ArtistAlbumBrief
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Толерантный разбор альбома из произвольного JSON-объекта Яндекса.
 * Название берётся из «title» или «name», исполнитель — из массива «artists»
 * (или объекта «artist»), обложка — из «coverUri»/«cover»/«ogImage».
 */
internal fun parseAlbumBrief(album: JsonObject): ArtistAlbumBrief? {
    val id = (album["id"] as? JsonPrimitive)?.longOrNull ?: return null
    if (id <= 0L) return null
    val title = ((album["title"] as? JsonPrimitive)?.contentOrNull
        ?: (album["name"] as? JsonPrimitive)?.contentOrNull)?.trim().orEmpty()
    val artistName = run {
        val fromArray = (album["artists"] as? JsonArray)
            ?.mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
            ?.firstOrNull { it.isNotBlank() }
        fromArray
            ?: ((album["artist"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }
    val coverUri = (album["coverUri"] as? JsonPrimitive)?.contentOrNull
        ?: (album["cover"] as? JsonObject)?.let { (it["uri"] as? JsonPrimitive)?.contentOrNull }
        ?: (album["ogImage"] as? JsonPrimitive)?.contentOrNull
    return ArtistAlbumBrief(
        id = id,
        title = title,
        year = (album["year"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull(),
        trackCount = (album["trackCount"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0,
        coverUri = coverUri,
        artistName = artistName,
    )
}

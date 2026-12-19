package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmCatalog.YtmAlbum
import io.github.audiz.fckcensor.YtmCatalog.YtmTrack
import io.github.audiz.fckcensor.YtmCatalog.flexCol
import io.github.audiz.fckcensor.YtmCatalog.textRuns
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.models.YouTubeArtistReleasesResult
import kotlinx.serialization.json.*

// Based on the radio and catalogue navigation in YamSync's YouTubeMusicClient.
// Reuse the same account, HTTP client, artwork and track models as the main search.
object YtmDiscovery {
    private val video = Regex("[A-Za-z0-9_-]{11}")
    private val listId = Regex("VL[A-Za-z0-9_-]+")
    private val albumId = Regex("MPRE[A-Za-z0-9_-]+")

    suspend fun playlists(query: String): List<YtmAlbum> {
        if (query.isBlank()) return emptyList()
        val root = YtmCatalog.discoveryRequest("search", buildJsonObject {
            put("query", query)
            put("params", "EgWKAQIoAWoKEAkQChAEEAMQBA==")
        }) ?: return emptyList()
        return collections(root, playlists = true).take(16)
    }

    suspend fun playlistTracks(id: String): List<YtmTrack> =
        if (listId.matches(id)) YtmCatalog.browsePlaylistTracks(id, 500) else emptyList()

    suspend fun releases(artistId: String? = null): List<YtmAlbum> {
        val root = YtmCatalog.discoveryRequest("browse", buildJsonObject {
            put("browseId", artistId ?: "FEmusic_new_releases_albums")
        }) ?: return emptyList()
        return collections(root, playlists = false).take(60)
    }

    private val artistIdPattern = Regex("UC[A-Za-z0-9_-]+")
    private val releaseYear = Regex("""\b(?:19|20)\d{2}\b""")

    internal fun matchingArtist(name: String, candidates: List<YtmCatalog.YtmArtist>): String? {
        val normalized = name.trim().takeIf { it.isNotBlank() } ?: return null
        return candidates.firstOrNull {
            artistIdPattern.matches(it.browseId) && it.name.trim().equals(normalized, ignoreCase = true)
        }?.browseId
    }

    suspend fun artistId(name: String): String? =
        matchingArtist(name, YtmCatalog.searchArtists(name, limit = 5))

    suspend fun recentReleases(id: String, name: String, year: Int): YouTubeArtistReleasesResult? {
        if (!artistIdPattern.matches(id)) return null
        val root = YtmCatalog.discoveryRequest("browse", buildJsonObject { put("browseId", id) }) ?: return null
        return artistReleases(root, id, name, year)
    }

    /** Reuse one artist page for both releases and related artists, without another search. */
    internal fun artistReleases(root: JsonElement, id: String, name: String, year: Int): YouTubeArtistReleasesResult {
        val albums = collections(root, playlists = false).mapNotNull { item ->
            val subtitle = item.artistName.orEmpty()
            val released = releaseYear.findAll(subtitle).lastOrNull()?.value?.toIntOrNull() ?: return@mapNotNull null
            if (released !in (year - 1)..year || item.coverUrl.isNullOrBlank()) return@mapNotNull null
            val type = when {
                subtitle.contains("single", true) || subtitle.contains("сингл", true) -> "single"
                subtitle.contains("EP", true) || subtitle.contains("мини-альбом", true) -> "ep"
                else -> "album"
            }
            NewReleaseAlbum(
                id = -kotlin.math.abs(item.browseId.hashCode().toLong()).coerceAtLeast(1L),
                title = item.title, artists = listOf(name), year = released, type = type,
                coverUri = item.coverUrl, externalBrowseId = item.browseId,
            )
        }
        val related = renderers(root, "musicTwoRowItemRenderer").mapNotNull { item ->
            val channel = item.child("navigationEndpoint")?.child("browseEndpoint")?.value("browseId")
                ?: return@mapNotNull null
            if (channel == id || !artistIdPattern.matches(channel)) return@mapNotNull null
            val artist = textRuns(item["title"]).trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            artist to channel
        }.distinctBy { it.second }.take(8)
        return YouTubeArtistReleasesResult(id, name, albums, related)
    }

    suspend fun radio(id: String): List<YtmTrack> {
        if (!video.matches(id)) return emptyList()
        val root = YtmCatalog.discoveryRequest("next", buildJsonObject {
            put("videoId", id)
            put("playlistId", "RDAMVM$id")
            put("isAudioOnly", true)
        }) ?: return emptyList()
        return radioTracks(root, id)
    }

    data class Mix(val id: String, val title: String) {
        val supermix get() = title.lowercase().filter { it.isLetterOrDigit() } in
            setOf("mysupermix", "мойсупермикс", "супермикс", "супермиксдлявас", "вашсупермикс")
    }

    private val mixId = Regex("RD[A-Za-z0-9_-]+")
    internal fun mixes(root: JsonElement): List<Mix> =
        renderers(root, "musicTwoRowItemRenderer", "musicResponsiveListItemRenderer").mapNotNull { item ->
            val title = textRuns(item["title"] ?: flexCol(item, 0)).trim()
            val endpoint = item.child("navigationEndpoint")
            val id = endpoint?.child("browseEndpoint")?.value("browseId")?.removePrefix("VL")
                ?: endpoint?.child("watchPlaylistEndpoint")?.value("playlistId")
                ?: endpoint?.child("watchEndpoint")?.value("playlistId")
                ?: YtmCatalog.browseIdOf(item, 0)?.removePrefix("VL")
            if (id == null || !mixId.matches(id) || title.isEmpty()) return@mapNotNull null
            Mix(id, title)
        }.distinctBy { it.id }

    suspend fun personalMixes(): List<Mix> {
        if (!YtmCatalog.isAuthorized) return emptyList()
        val root = YtmCatalog.discoveryRequest("browse", buildJsonObject {
            put("browseId", "FEmusic_mixed_for_you")
        }) ?: error("YouTube Music")
        return mixes(root)
    }

    // The personalised playlist can be missing from Mixed for you even when its own page works.
    // It's a shared catalogue ID. Only the signed-in account supplies the tracks.
    private const val SUPER_MIX = "RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY"

    suspend fun supermixTracks(): List<YtmTrack> {
        if (!YtmCatalog.isAuthorized) return emptyList()
        val page = YtmCatalog.discoveryRequest("browse", buildJsonObject {
            put("browseId", "VL$SUPER_MIX")
        }) ?: return emptyList()
        return parseSupermix(page)
    }

    internal fun parseSupermix(page: JsonElement): List<YtmTrack> {
        val header = renderers(page, "musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer")
            .firstOrNull() ?: return emptyList()
        if (!Mix(SUPER_MIX, textRuns(header["title"])).supermix) return emptyList()
        val shelf = renderers(page, "musicPlaylistShelfRenderer").firstOrNull() ?: return emptyList()
        return renderers(shelf, "musicResponsiveListItemRenderer")
            .filterNot { it.value("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" }
            .mapNotNull(YtmCatalog::trackOf)
            .filter { video.matches(it.videoId) }.distinctBy { it.videoId }
    }

    suspend fun mixTracks(id: String): List<YtmTrack> {
        if (!mixId.matches(id) || !YtmCatalog.isAuthorized) return emptyList()
        val response = YtmCatalog.discoveryRequest("next", buildJsonObject {
            put("playlistId", id)
            put("isAudioOnly", true)
        })
        val tracks = response?.let { radioTracks(it, "") }.orEmpty()
        if (tracks.isNotEmpty()) return tracks
        return YtmCatalog.browsePlaylistTracks("VL$id", 50)
    }

    private fun JsonObject.child(key: String) = this[key] as? JsonObject
    private fun JsonObject.value(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.cover(): String? {
        val thumbnail = child("thumbnailRenderer") ?: child("thumbnail")
        val images = thumbnail?.child("musicThumbnailRenderer")?.child("thumbnail") ?: thumbnail
        return ((images?.get("thumbnails") as? JsonArray)?.lastOrNull() as? JsonObject)?.value("url")
    }

    private fun renderers(root: JsonElement, vararg names: String): List<JsonObject> = buildList {
        fun walk(node: JsonElement) {
            when (node) {
                is JsonObject -> node.forEach { (name, value) ->
                    if (name in names && value is JsonObject) add(value) else walk(value)
                }
                is JsonArray -> node.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
    }

    internal fun collections(root: JsonElement, playlists: Boolean): List<YtmAlbum> =
        renderers(root, "musicTwoRowItemRenderer", "musicResponsiveListItemRenderer").mapNotNull { item ->
            val id = item.child("navigationEndpoint")?.child("browseEndpoint")?.value("browseId")
                ?: YtmCatalog.browseIdOf(item, 0) ?: return@mapNotNull null
            if (!(if (playlists) listId else albumId).matches(id)) return@mapNotNull null
            val title = textRuns(item["title"] ?: flexCol(item, 0)).trim()
            if (title.isEmpty()) return@mapNotNull null
            YtmAlbum(id, title, textRuns(item["subtitle"] ?: flexCol(item, 1)).trim(), item.cover())
        }.distinctBy { it.browseId }

    // A radio item can carry the duration in the subtitle instead of lengthText.
    private val durationText = Regex("""(?:\d+:)?\d+:[0-5]\d""")
    private fun radioDuration(item: JsonObject): Long {
        val explicit = YtmCatalog.parseDuration(textRuns(item["lengthText"]))
        if (explicit > 0) return explicit
        for (field in listOf("longBylineText", "shortBylineText")) {
            for (piece in textRuns(item[field]).split('•')) {
                val value = piece.trim()
                if (durationText.matches(value)) return YtmCatalog.parseDuration(value)
            }
        }
        return 0
    }

    internal fun radioTracks(root: JsonElement, seed: String): List<YtmTrack> =
        renderers(root, "playlistPanelVideoRenderer").mapNotNull { item ->
            val id = item.value("videoId")?.trim() ?: return@mapNotNull null
            val title = textRuns(item["title"]).trim()
            if (id == seed || !video.matches(id) || title.isBlank() ||
                item["unplayableText"] != null || item.value("isPlayable") == "false") return@mapNotNull null
            val byline = item.child("longBylineText") ?: item.child("shortBylineText")
            val links = (byline?.get("runs") as? JsonArray).orEmpty().mapNotNull link@{ run ->
                val row = run as? JsonObject ?: return@link null
                val key = row.child("navigationEndpoint")?.child("browseEndpoint")?.value("browseId")
                    ?: return@link null
                key to row.value("text").orEmpty()
            }
            val artist = links.firstOrNull { it.first.startsWith("UC") }
            val artistName = textRuns(item["shortBylineText"]).substringBefore('•').trim().ifBlank {
                artist?.second ?: textRuns(byline).substringBefore('•').trim()
            }
            YtmTrack(id, title, artistName, artist?.first, radioDuration(item), item.cover(),
                links.firstOrNull { it.first.startsWith("MPRE") }?.second)
        }.distinctBy { it.videoId }.take(50)
}

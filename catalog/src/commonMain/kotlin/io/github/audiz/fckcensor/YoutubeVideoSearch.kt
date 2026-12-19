package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.Candidate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

/** Public videos have a different result format from songs on music.youtube.com. */
internal object YoutubeVideoSearch {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")

    suspend fun search(
        query: String,
        direct: suspend (String) -> JsonObject? = YtmCatalog::guestVideoSearch,
        fallback: suspend () -> List<YtmCatalog.YtmTrack>,
    ): List<YtmCatalog.YtmTrack> {
        val hits = try {
            withTimeoutOrNull(5_500) { direct(query)?.let(::parse) }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        // Live and upcoming videos have no fixed duration. Keep long mixes.
        return hits.mapNotNull { item ->
            val id = item.videoId
            if (!videoId.matches(id) || item.durationSec <= 0L || item.uploader.isBlank()) return@mapNotNull null
            YtmCatalog.YtmTrack(id, item.title, item.uploader, null, item.durationSec,
                "https://i.ytimg.com/vi/$id/hqdefault.jpg", null)
        }.ifEmpty { fallback() }
    }

    internal fun parse(root: JsonObject): List<Candidate> {
        val out = ArrayList<Candidate>()
        fun textOf(element: JsonElement?): String {
            val obj = element as? JsonObject ?: return ""
            return (obj["runs"] as? JsonArray)
                ?.joinToString("") { run ->
                    (run as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty()
                }
                ?.takeIf { it.isNotBlank() }
                ?: obj["simpleText"]?.jsonPrimitive?.content.orEmpty()
        }

        fun lockupCandidate(node: JsonObject): Candidate? {
            val contentType = node["contentType"]?.jsonPrimitive?.content.orEmpty()
            if (contentType.isNotBlank() && "VIDEO" !in contentType) return null
            val videoId = node["contentId"]?.jsonPrimitive?.content.orEmpty()
            val metadata = (node["metadata"] as? JsonObject)
                ?.get("lockupMetadataViewModel") as? JsonObject
            val title = ((metadata?.get("title") as? JsonObject)
                ?.get("content") as? JsonPrimitive)?.content.orEmpty().trim()
            if (videoId.isBlank() || title.isBlank()) return null

            val rows = (((metadata?.get("metadata") as? JsonObject)
                ?.get("contentMetadataViewModel") as? JsonObject)
                ?.get("metadataRows") as? JsonArray).orEmpty()
            val uploader = rows.firstNotNullOfOrNull { row ->
                (((row as? JsonObject)?.get("metadataParts") as? JsonArray).orEmpty())
                    .firstNotNullOfOrNull { part ->
                        val text = ((((part as? JsonObject)?.get("text") as? JsonObject)
                            ?.get("content") as? JsonPrimitive)?.content.orEmpty()).trim()
                        text.takeIf {
                            it.isNotBlank() && !it.contains("view", true) &&
                                !it.contains("просмотр", true) && !it.contains("ago", true)
                        }
                    }
            }.orEmpty()

            val thumbnail = (node["contentImage"] as? JsonObject)
                ?.get("thumbnailViewModel") as? JsonObject
            val overlays = (thumbnail?.get("overlays") as? JsonArray).orEmpty()
            var duration = 0L
            for (overlay in overlays) {
                val obj = overlay as? JsonObject ?: continue
                val badges = (((obj["thumbnailOverlayBadgeViewModel"] as? JsonObject)
                    ?.get("thumbnailBadges") as? JsonArray).orEmpty()) +
                    (((obj["thumbnailBottomOverlayViewModel"] as? JsonObject)
                        ?.get("badges") as? JsonArray).orEmpty())
                for (badge in badges) {
                    val text = (((badge as? JsonObject)?.get("thumbnailBadgeViewModel") as? JsonObject)
                        ?.get("text") as? JsonPrimitive)?.content.orEmpty()
                    duration = YtmMatcher.parseDurationSec(text)
                    if (duration > 0L) break
                }
                if (duration > 0L) break
            }
            return Candidate(videoId, title, uploader, duration)
        }

        fun walk(element: JsonElement?) {
            when (element) {
                null -> Unit
                is JsonObject -> {
                    (element["lockupViewModel"] as? JsonObject)?.let(::lockupCandidate)?.let(out::add)
                    val node = (element["videoRenderer"] as? JsonObject)
                        ?: (element["gridVideoRenderer"] as? JsonObject)
                    if (node != null) {
                        val videoId = node["videoId"]?.jsonPrimitive?.content.orEmpty()
                        val title = textOf(node["title"]).trim()
                        if (videoId.isNotBlank() && title.isNotBlank()) {
                            val uploader = textOf(node["ownerText"]).ifBlank {
                                textOf(node["longBylineText"])
                            }.trim()
                            val duration = YtmMatcher.parseDurationSec(textOf(node["lengthText"]))
                            out += Candidate(videoId, title, uploader, duration)
                        }
                    }
                    element.values.forEach(::walk)
                }
                is JsonArray -> element.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return out.distinctBy { it.videoId }.take(24)
    }
}

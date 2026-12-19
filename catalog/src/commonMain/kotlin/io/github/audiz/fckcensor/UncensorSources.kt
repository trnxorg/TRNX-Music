package io.github.audiz.fckcensor

import io.github.audiz.fckcensor.YtmMatcher.AudioStream
import io.github.audiz.network.CatalogNetwork
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLQueryComponent
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

/** Only resolve the recording selected by the user. No parallel queries to third-party mirrors. */
internal object UncensorSources {
    suspend fun streamAny(videoId: String): AudioStream? {
        // Old queues may point to a specific Archive item.
        if (videoId.startsWith("ia:")) return withTimeoutOrNull(8_000) { streamArchive(videoId) }
        val engine = YoutubeEngines.installed
        return playbackStream(
            mode = if (engine == null) YoutubePlayback.FAST else YoutubeEngines.playback,
            direct = {
                YtmCatalog.getStream(videoId)?.let {
                    AudioStream(it.url, it.mimeType, it.bitrate, it.contentLength, it.userAgent, it.loudnessDb)
                }
            },
            allDirect = { YtmCatalog.downloadStreams(videoId) },
            alternative = { engine?.audioStreams(videoId).orEmpty() },
            verify = YtmCatalog::verifyExternalAudio,
        ).also {
            if (it == null && YtmCatalog.lastError == null) YtmCatalog.lastError = "Не удалось получить аудио YouTube"
        }
    }

    private suspend fun streamArchive(videoId: String): AudioStream? {
        if (!videoId.startsWith("ia:")) return null
        val id = videoId.removePrefix("ia:")
        if (!id.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]*"))) return null
        val response = CatalogNetwork.youtube.get("https://archive.org/metadata/$id")
        if (response.status.value != 200) return null
        val meta = response.bodyAsText()
        val obj = runCatching { Json.parseToJsonElement(meta).jsonObject }.getOrNull() ?: return null
        val files = obj["files"]?.jsonArray ?: return null
        val best = files.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val audio = name.endsWith(".mp3", true) || name.endsWith(".ogg", true) ||
                name.endsWith(".opus", true) || name.endsWith(".m4a", true) || name.endsWith(".flac", true)
            if (!audio) return@mapNotNull null
            name to (o["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L)
        }.maxByOrNull { it.second } ?: return null
        val enc = best.first.split("/").joinToString("/") {
            it.encodeURLQueryComponent().replace("+", "%20")
        }
        return AudioStream(
            url = "https://archive.org/download/$id/$enc",
            mimeType = when (best.first.substringAfterLast('.').lowercase()) {
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "flac" -> "audio/flac"
                "opus" -> "audio/ogg; codecs=opus"
                else -> "audio/ogg"
            },
            bitrate = 0,
            contentLength = best.second.takeIf { it > 0 },
        )
    }
}

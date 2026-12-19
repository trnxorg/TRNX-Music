package io.github.audiz.fckcensor

/** Installed by Android. On other platforms YamSync keeps its existing client. */
interface YoutubeEngine {
    val version: String
    suspend fun update(): String
    suspend fun search(query: String): List<YtmCatalog.YtmTrack>
    suspend fun audioStreams(videoId: String): List<YtmMatcher.AudioStream>
}

enum class YoutubePlayback {
    AUTO, FAST, QUALITY;

    companion object {
        fun fromSetting(value: String?) = entries.firstOrNull { it.name == value } ?: AUTO
    }
}

object YoutubeEngines {
    @kotlin.concurrent.Volatile
    var playback = YoutubePlayback.AUTO
        set(value) {
            if (field == value) return
            field = value
            YtmFallback.clearYoutubeStreams()
        }

    @kotlin.concurrent.Volatile
    var installed: YoutubeEngine? = null
}

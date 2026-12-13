package io.github.audiz.fckcensor

/** Installed by Android. On other platforms YamSync keeps its existing client. */
interface YoutubeEngine {
    val version: String
    suspend fun update(): String
    suspend fun search(query: String): List<YtmCatalog.YtmTrack>
    suspend fun audioStreams(videoId: String): List<YtmMatcher.AudioStream>
}

object YoutubeEngines {
    @kotlin.concurrent.Volatile
    var installed: YoutubeEngine? = null
}

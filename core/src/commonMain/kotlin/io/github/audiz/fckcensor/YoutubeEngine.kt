package io.github.audiz.fckcensor

import io.github.audiz.models.DownloadedTrackAudio

/** Installed by Android. On other platforms YamSync keeps its existing client. */
interface YoutubeEngine {
    val version: String
    suspend fun update(): String
    suspend fun search(query: String): List<YtmCatalog.YtmTrack>
    suspend fun stream(videoId: String): YtmMatcher.AudioStream
    suspend fun download(videoId: String): DownloadedTrackAudio
}

object YoutubeEngines {
    @kotlin.concurrent.Volatile
    var installed: YoutubeEngine? = null

    @kotlin.concurrent.Volatile
    var useBuiltinAudio: Boolean = false

    val audioEngine get() = installed?.takeUnless { useBuiltinAudio }
}

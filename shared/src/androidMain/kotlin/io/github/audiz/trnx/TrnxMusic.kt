package io.github.audiz.trnx

import android.content.Context
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.loadAppConfig
import io.github.audiz.torrent.Trackers

fun installTrnxServices(context: Context) {
    if (YoutubeEngines.installed != null) return
    YoutubeEngines.installed = YoutubeBackend(context.applicationContext)
    YoutubeEngines.useBuiltinAudio = loadAppConfig("trnx_youtube_engine") == "builtin"
    Trackers.direct = RutrackerClient(context.applicationContext)
}

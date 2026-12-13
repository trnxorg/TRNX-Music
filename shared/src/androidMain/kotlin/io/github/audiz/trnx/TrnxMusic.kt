package io.github.audiz.trnx

import android.content.Context
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.torrent.Trackers

fun installTrnxServices(context: Context) {
    if (YoutubeEngines.installed != null) return
    YoutubeEngines.installed = YoutubeBackend(context.applicationContext)
    io.github.audiz.soundcloud.SoundCloud.client = AndroidSoundCloud(context.applicationContext)
    Trackers.direct = RutrackerClient(context.applicationContext)
}

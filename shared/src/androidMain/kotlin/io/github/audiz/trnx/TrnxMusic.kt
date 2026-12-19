package io.github.audiz.trnx

import android.content.Context
import io.github.audiz.publishAudioFile
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.torrent.Trackers

fun installTrnxServices(context: Context) {
    if (YoutubeEngines.installed != null) return
    YoutubeEngines.installed = YoutubeBackend(context.applicationContext)
    SoundCloud.client = AndroidSoundCloud(context.applicationContext, SoundCloud::clear) {
            path, length, duration, beforePublish, write ->
        publishAudioFile(path, length, duration, beforePublish, write).path
    }
    Trackers.direct = RutrackerClient(context.applicationContext)
}

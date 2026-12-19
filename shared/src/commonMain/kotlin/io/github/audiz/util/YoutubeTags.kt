package io.github.audiz.util

import io.github.audiz.fckcensor.YoutubeAudioSource
import io.github.audiz.fckcensor.YoutubeReadFailure

internal suspend fun YoutubeAudioSource.writeTagged(tags: AudioTags, write: AudioOutput) {
    if (extension != "webm" && extension != "m4a") {
        throw YoutubeReadFailure("Неподдерживаемый формат аудио YouTube")
    }
    try {
        writeTaggedAudio(extension, length, ::read, tags, write)
    } catch (e: IllegalArgumentException) {
        throw YoutubeReadFailure("Не удалось прочитать аудиоконтейнер YouTube", e)
    }
}

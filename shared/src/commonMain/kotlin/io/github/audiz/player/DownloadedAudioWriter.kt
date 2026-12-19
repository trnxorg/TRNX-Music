package io.github.audiz.player

import io.github.audiz.api.youtubeDownload
import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.fckcensor.YoutubeDownload
import io.github.audiz.sanitizeDirName
import io.github.audiz.util.AudioTags
import io.github.audiz.writeYoutubeFile
import kotlinx.coroutines.withContext
import io.github.audiz.models.DownloadedTrackAudio
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.saveVerifiedTrackFile
import io.github.audiz.ui.CoverImageLoader
import io.github.audiz.util.AudioMetadataTagger

/**
 * 💾 Сохранение полученного аудио трека в музыкальную библиотеку:
 * имя файла, папка сервиса, встраивание тегов и обложки.
 *
 * Общая логика для обычного запуска, LQ-фоллбэка, повторной попытки после сбоя потока и предзагрузки.
 */
internal class DownloadedAudioWriter(
    private val repository: MusicRepository,
    private val localTrackResolver: LocalTrackResolver,
    private val findTrackInfo: (String) -> FullTrackInfo?,
) {
    private fun basePath(trackId: String): String =
        "${localTrackResolver.getMusicStoragePath()}/${DownloadPlatform.of(trackId).folder}"

    /**
     * Возвращает проверенный путь, включая резервную папку Android.
     * [coverUri] имеет приоритет над обложкой из метаданных трека.
     */
    suspend fun save(
        trackId: String,
        title: String,
        artist: String,
        audio: DownloadedTrackAudio,
        coverUri: String?,
    ): String {
        val extension = fileExtension(audio)
        val displayTitle = LocalTrackResolver.formatTrackTitle(title, findTrackInfo(trackId)?.version)
        val taggedBytes = tagAudio(trackId, displayTitle, artist, extension, audio.result, coverUri)
        return savePrepared(trackId, artist, displayTitle, taggedBytes.extension, taggedBytes.bytes, downloadKey(trackId))
    }

    suspend fun saveSoundCloud(
        trackId: String, id: Long, tags: AudioTags, key: String?,
        mode: io.github.audiz.soundcloud.CloudSave = io.github.audiz.soundcloud.CloudSave.AUTO,
        exportPath: ((String) -> String)? = null,
    ): String = withContext(DispatcherIO) {
        val artist = tags.artist
        val title = tags.title
        val directory = sanitizeDirName(artist.ifBlank { "SoundCloud" })
        require(directory != "." && directory != "..")
        val label = if (key == null) title else "$title [$key]"
        val beforeWrite = LocalTrackResolver.globalCacheVersion
        val base = basePath(trackId)
        val saved = io.github.audiz.soundcloud.SoundCloud.backend.save(id, mode, tags, { ext ->
            exportPath?.invoke(ext) ?: "$base/$directory/${fileName(artist, label, ext)}"
        }) { check(key == downloadKey(trackId)) { "Версия изменилась. Повторите загрузку" } }
        if (exportPath == null) localTrackResolver.rememberSaved(saved, beforeWrite)
        saved
    }

    suspend fun saveYoutube(
        trackId: String,
        request: YoutubeDownload,
        tags: AudioTags,
        key: String?,
        expectedDurationMs: Long,
        exportPath: ((String) -> String)? = null,
        onSavedLoudness: ((String, Double?) -> Unit)? = null,
    ): String = withContext(DispatcherIO) {
        val label = if (key == null) tags.title else "${tags.title} [$key]"
        val directory = sanitizeDirName(tags.artist.ifBlank { "Unknown Artist" })
        require(directory != "." && directory != "..")
        val base = basePath(trackId)
        val beforeWrite = LocalTrackResolver.globalCacheVersion
        var loudnessDb: Double? = null
        val saved = request.save { source ->
            loudnessDb = source.loudnessDb
            val extension = if (source.extension == "webm") "opus" else source.extension
            val path = exportPath?.invoke(extension) ?: "$base/$directory/${fileName(tags.artist, label, extension)}"
            writeYoutubeFile(path, source, tags, expectedDurationMs) {
                check(key == downloadKey(trackId)) { "Версия изменилась. Повторите загрузку" }
            }
        }
        if (exportPath == null) {
            localTrackResolver.rememberSaved(saved.path, beforeWrite)
            onSavedLoudness?.invoke(saved.path, loudnessDb)
        }
        saved.path
    }

    /** Also used if playback falls back to a file instead of the streaming proxy. */
    suspend fun recordYoutube(
        trackId: String, title: String, artist: String, coverUri: String?,
    ): String? {
        val key = downloadKey(trackId)
        val request = repository.youtubeDownload(trackId) ?: return null
        val info = findTrackInfo(trackId)
        val album = info?.albums?.firstOrNull()
        val cover = CoverImageLoader.formatCoverUrl(coverUri ?: info?.coverUri, 600)
            ?: "https://i.ytimg.com/vi/${request.videoId}/hqdefault.jpg"
        val tags = AudioTags(
            LocalTrackResolver.formatTrackTitle(title, info?.version), artist, album?.title,
            album?.year?.toString(), repository.fetchImageBytes(cover),
        )
        return saveYoutube(trackId, request, tags, key, info?.durationMs ?: 0L)
    }

    fun savePrepared(
        trackId: String, artist: String, title: String, extension: String, bytes: ByteArray,
        key: String?, expectedDurationMs: Long = 0L,
    ): String {
        val label = if (key == null) title else "$title [$key]"
        val beforeWrite = LocalTrackResolver.globalCacheVersion
        val info = saveVerifiedTrackFile(
            basePath(trackId), artist, fileName(artist, label, extension), bytes, expectedDurationMs,
        )
        check(info.isValid) { info.error ?: "Файл не прошёл проверку" }
        localTrackResolver.rememberSaved(info.path, beforeWrite)
        return info.path
    }

    private suspend fun tagAudio(
        trackId: String,
        title: String,
        artist: String,
        extension: String,
        rawAudioBytes: ByteArray,
        coverUri: String?,
    ): AudioMetadataTagger.Prepared {
        val info = findTrackInfo(trackId)
        val effectiveCoverUri = coverUri ?: info?.coverUri
        val coverBytes = effectiveCoverUri?.let { uri ->
            val url = CoverImageLoader.formatCoverUrl(uri, 600)
            if (url != null) repository.fetchImageBytes(url) else null
        }
        return AudioMetadataTagger.prepareFile(
            audioBytes = rawAudioBytes,
            extension = extension,
            title = title,
            artist = artist,
            album = info?.albums?.firstOrNull()?.title,
            year = info?.albums?.firstOrNull()?.year?.toString(),
            coverBytes = coverBytes
        )
    }

    companion object {
        fun fileExtension(audio: DownloadedTrackAudio): String {
            val raw = audio.type.substringBefore("-")
            return if (raw.equals("aac", ignoreCase = true)) "m4a" else raw
        }

        fun fileName(artist: String, title: String, extension: String): String =
            LocalTrackResolver.sanitizeKeepSpaces(
                if (artist.isNotEmpty()) "$artist — $title.$extension" else "$title.$extension"
            )

        /** Битрейт из ответа сервера, из строки кодека либо по размеру и длительности. */
        fun resolveBitrate(audio: DownloadedTrackAudio, durationMs: Long): Int? {
            val fromType = audio.type.substringAfter("-").substringBefore("-").toIntOrNull()
            return audio.bitrate?.takeIf { it > 0 }
                ?: fromType?.takeIf { it in 32..1000 }
                ?: bitrateFromSize(audio.result.size.toLong(), durationMs)
        }

        fun bitrateFromSize(sizeBytes: Long?, durationMs: Long): Int? =
            if (durationMs > 0 && sizeBytes != null && sizeBytes > 0) {
                ((sizeBytes * 8) / durationMs).toInt().takeIf { it > 0 }
            } else null
    }
}

package io.github.audiz.download

import io.github.audiz.api.youtubeDownload
import io.github.audiz.soundcloud.CloudSave
import io.github.audiz.soundcloud.SoundCloud
import io.github.audiz.models.isLocal
import io.github.audiz.player.downloadKey
import io.github.audiz.player.DownloadedAudioWriter
import io.github.audiz.fckcensor.YtmFallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.clearAllDownloadedMusic
import io.github.audiz.clearPlaylistsCache
import io.github.audiz.copyFileToDirectPath
import io.github.audiz.deleteTrackFile
import io.github.audiz.loadAppConfig
import io.github.audiz.localFileExists
import io.github.audiz.inspectLocalAudioFile
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.saveAppConfig
import io.github.audiz.saveFileToDirectPath
import io.github.audiz.models.BatchTrackDownloadInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.isLocalTrackId
import io.github.audiz.ui.CoverImageLoader
import io.github.audiz.util.AudioMetadataTagger
import io.github.audiz.util.AudioTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.MutableStateFlow
import io.github.audiz.player.TrackLoudnessStore
import io.github.audiz.player.originalLoudness
import io.github.audiz.util.AppLogger

/** Не даёт полной фоновой предзагрузке конкурировать за память с пакетным скачиванием альбома. */
object DownloadMemoryGuard {
    private val albumActive = MutableStateFlow(false)
    val isAlbumActive: Boolean get() = albumActive.value
    internal fun setAlbumActive(active: Boolean) { albumActive.value = active }
}

sealed interface TrackDownloadResult
data class SavedTrack(val path: String, val alreadyPresent: Boolean) : TrackDownloadResult
data class TrackDownloadFailure(val message: String, val retryable: Boolean = false) : TrackDownloadResult

// Based on YamSync's classifyDownloadError. Never expose a signed URL in a playlist report.
internal fun downloadFailure(error: Throwable): TrackDownloadFailure {
    val raw = error.message.orEmpty()
    val status = Regex("""\b(401|403|404|429|500|502|503|504)\b""").find(raw)?.value
    val reason = when {
        status == "401" -> "Требуется вход в аккаунт"
        status == "403" || raw.contains("no-rights", true) -> "Трек недоступен для этого аккаунта или региона"
        status == "404" -> "Трек не найден на сервере"
        status == "429" -> "Слишком много запросов. Попробуйте позже"
        status != null || isRetryableDownloadFailure(raw) -> "Временная ошибка сети или сервера"
        raw.contains("ENOSPC", true) -> "Недостаточно места для записи"
        raw.contains("EACCES", true) -> "Нет доступа к папке загрузки"
        raw.contains("://") || raw.contains("token", true) || raw.contains("authorization", true) -> "Ошибка загрузки"
        else -> raw.lineSequence().first().take(140).ifBlank { "Не удалось загрузить трек" }
    }
    return TrackDownloadFailure(reason, status in setOf("429", "500", "502", "503", "504") ||
        (status == null && isRetryableDownloadFailure(raw)))
}

internal fun canUseBatchLink(id: String): Boolean =
    id.substringBefore(':').toLongOrNull()?.let { it > 0L } == true &&
        YtmFallback.getOverride(id) == null && !YtmFallback.isKnownCensoredTrack(id)

/** Повтор имеет смысл только для временных сетевых ошибок, а не для прав, токенов и невалидного аудио. */
internal fun isRetryableDownloadFailure(message: String): Boolean {
    val m = message.lowercase()
    return listOf(
        "timeout", "timed out", "обрыв", "оборвал", "connect", "socket", "reset",
        "http 429", "http 500", "http 502", "http 503", "http 504",
        "unexpected end", "short read", "диапазон",
    ).any { it in m }
}

/** Отсекает preview, обрыв и чужой аудиофайл, но допускает разницу контейнеров и пауз на краях. */
internal fun audioDurationMismatchError(expectedMs: Long, actualMs: Long): String? {
    if (expectedMs <= 0L || actualMs <= 0L) return null
    val toleranceMs = maxOf(15_000L, expectedMs / 10L)
    val differenceMs = if (actualMs >= expectedMs) actualMs - expectedMs else expectedMs - actualMs
    if (differenceMs <= toleranceMs) return null
    return "длительность ${actualMs / 1000L} с вместо ожидаемых ${expectedMs / 1000L} с"
}

internal fun buildAlbumDownloadSummary(
    albumTitle: String,
    newlyDownloaded: Int,
    alreadyPresent: Int,
    failedTitles: List<String>,
): String {
    val counts = "скачано сейчас и проверено: $newlyDownloaded; уже на диске и проверено: $alreadyPresent"
    if (failedTitles.isEmpty()) {
        return if (newlyDownloaded == 0 && alreadyPresent > 0) {
            "✅ Альбом «$albumTitle»: новые загрузки не выполнялись — $alreadyPresent файлов уже были на диске и прошли проверку"
        } else {
            "✅ Альбом «$albumTitle»: $counts"
        }
    }
    val details = failedTitles.take(2).joinToString("; ")
    return "Альбом «$albumTitle»: $counts; ошибок: ${failedTitles.size}. $details" +
        if (failedTitles.size > 2) "…" else ""
}

class DownloadManager(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    val localTrackResolver: LocalTrackResolver,
    private val getSelectedQuality: () -> String,
    private val getPlayingTrackId: () -> String?,
    private val getPlayingTrackTitle: () -> String,
    private val getPlayingArtistName: () -> String,
    private val getPlayingFilePath: () -> String?,
    private val onUpdatePlayingFilePath: (String) -> Unit = {},
    private val onStopPlayback: () -> Unit = {},
    private val onTrackDeleted: ((trackId: String, wasPlaying: Boolean, removePlaylistEntries: Boolean) -> Unit)? = null,
    private val onAllTracksCleared: (() -> Unit)? = null,
    private val onError: (String) -> Unit = {},
    private val onStatusMessage: (String) -> Unit = {},
    private val findTrackInfo: ((String) -> FullTrackInfo?)? = null,
    private val getPlayingTrackCoverUrl: (() -> String?)? = null,
    private val onStorageStatusMessage: (String) -> Unit = onStatusMessage
) {
    internal var trackLoudnessStore: TrackLoudnessStore? = null
    /**
     * Вторичный конструктор для 100% обратной совместимости.
     */
    constructor(
        scope: CoroutineScope,
        repository: MusicRepository,
        getMusicStoragePath: () -> String,
        getSelectedQuality: () -> String,
        getPlayingTrackId: () -> String?,
        getPlayingTrackTitle: () -> String,
        getPlayingArtistName: () -> String,
        getPlayingFilePath: () -> String?,
        onUpdatePlayingFilePath: (String) -> Unit = {},
        onStopPlayback: () -> Unit = {},
        onTrackDeleted: ((trackId: String, wasPlaying: Boolean, removePlaylistEntries: Boolean) -> Unit)? = null,
        onAllTracksCleared: (() -> Unit)? = null,
        onError: (String) -> Unit = {},
        onStatusMessage: (String) -> Unit = {},
        findTrackInfo: ((String) -> FullTrackInfo?)? = null,
        getPlayingTrackCoverUrl: (() -> String?)? = null
    ) : this(
        scope = scope,
        repository = repository,
        localTrackResolver = LocalTrackResolver(getMusicStoragePath),
        getSelectedQuality = getSelectedQuality,
        getPlayingTrackId = getPlayingTrackId,
        getPlayingTrackTitle = getPlayingTrackTitle,
        getPlayingArtistName = getPlayingArtistName,
        getPlayingFilePath = getPlayingFilePath,
        onUpdatePlayingFilePath = onUpdatePlayingFilePath,
        onStopPlayback = onStopPlayback,
        onTrackDeleted = onTrackDeleted,
        onAllTracksCleared = onAllTracksCleared,
        onError = onError,
        onStatusMessage = onStatusMessage,
        findTrackInfo = findTrackInfo,
        getPlayingTrackCoverUrl = getPlayingTrackCoverUrl
    )

    private val getMusicStoragePath: () -> String get() = localTrackResolver.getMusicStoragePath
    var downloadingTrackId by mutableStateOf<String?>(null)
        private set

    private companion object {
        const val MAX_ALBUM_TRACK_ATTEMPTS = 2
    }

    private val writer = DownloadedAudioWriter(repository, localTrackResolver) { findTrackInfo?.invoke(it) }

    var isTrackDownloading by mutableStateOf(false)
        private set

    var downloadVersion by mutableStateOf(0)
        private set

    var isRecordToDiskActive by mutableStateOf(loadAppConfig(io.github.audiz.AppConfigKeys.RECORD_TO_DISK)?.toBooleanStrictOrNull() ?: false)
        private set

    var isRecordOnlyListenedActive by mutableStateOf(
        loadAppConfig(io.github.audiz.AppConfigKeys.RECORD_TO_DISK_ONLY_LISTENED)?.toBooleanStrictOrNull() ?: false
    )
        private set

    fun incrementDownloadVersion() {
        localTrackResolver.invalidateCache()
        downloadVersion++
    }

    fun toggleRecordToDisk(active: Boolean = !isRecordToDiskActive) {
        isRecordToDiskActive = active
        saveAppConfig(io.github.audiz.AppConfigKeys.RECORD_TO_DISK, active.toString())
        AppLogger.d("DownloadManager", "Record to disk установлен в: $active")

        // Если включили сохранение всех треков во время воспроизведения несохраненного трека — сохраняем его на диск
        val playingId = getPlayingTrackId()
        if (active && !isRecordOnlyListenedActive && getPlayingFilePath() == null && playingId != null) {
            downloadTrack(playingId, getPlayingTrackTitle(), getPlayingArtistName())
        }
    }

    fun toggleRecordOnlyListened(active: Boolean = !isRecordOnlyListenedActive) {
        isRecordOnlyListenedActive = active
        saveAppConfig(io.github.audiz.AppConfigKeys.RECORD_TO_DISK_ONLY_LISTENED, active.toString())
    }

    val recordImmediately: Boolean get() = isRecordToDiskActive && !isRecordOnlyListenedActive
    val recordAfterListening: Boolean get() = isRecordToDiskActive && isRecordOnlyListenedActive

    /** Same validation, tags and destination as a manual download. Never block playback or a new track. */
    internal fun saveListenedTrack(id: String, title: String, artist: String, duration: Long) {
        if (!recordAfterListening || getMusicStoragePath().isBlank()) return
        if (getPlayingTrackId() != id || getPlayingFilePath() != null || isLocalTrackId(id) ||
            id.startsWith("spotify:") || io.github.audiz.fckcensor.TorrentRegistry.isTorrentTrackId(id) ||
            io.github.audiz.fckcensor.TorrentRegistry.has(id)) return
        val key = downloadKey(id)
        val cover = getPlayingTrackCoverUrl?.invoke()
        scope.launch {
            if (key != downloadKey(id) || !recordAfterListening) return@launch
            val result = ensureTrackFile(id, title, artist, coverUri = cover, expectedDurationMs = duration)
            if (result is TrackDownloadFailure) onStatusMessage("Не удалось сохранить «$title» — ${result.message}")
        }
    }

    val isCurrentTrackSavingToDisk: Boolean
        get() = isTrackDownloading && downloadingTrackId == getPlayingTrackId()

    /**
     * 🔥 Скачивание трека по клику (с автоматическим встраиванием обложки и метаданных)
     */
    fun downloadTrack(
        trackId: String,
        trackTitle: String,
        artistName: String,
        albumTitle: String? = null,
        year: String? = null,
        coverUri: String? = null,
        version: String? = null,
        durationMs: Long = 0L,
        cloudSave: CloudSave = CloudSave.AUTO,
    ) {
        if (isTrackDownloading) return
        if (isLocalTrackId(trackId)) {
            onStatusMessage("Уже на диске — $trackTitle")
            return
        }

        isTrackDownloading = true
        downloadingTrackId = trackId
        scope.launch {
            try {
                onStatusMessage("Скачивание — $trackTitle")
                val result = ensureTrackFile(
                    trackId, trackTitle, artistName, albumTitle = albumTitle, year = year, coverUri = coverUri,
                    version = version, expectedDurationMs = durationMs, cloudSave = cloudSave,
                )
                when (result) {
                    is SavedTrack -> {
                        val status = if (result.alreadyPresent) "Уже на диске" else "Сохранено"
                        onStatusMessage("$status — ${result.path}")
                    }
                    is TrackDownloadFailure -> onError("$trackTitle — ${result.message}")
                }
            } finally {
                isTrackDownloading = false
                downloadingTrackId = null
            }
        }
    }

    var albumDownloadCurrent by mutableStateOf(0)
        private set
    var albumDownloadTotal by mutableStateOf(0)
        private set

    /** Пакетное скачивание уже открытого Deezer-альбома в правах текущей сессии. */
    fun downloadAlbum(
        tracks: List<FullTrackInfo>,
        albumTitle: String,
        year: String? = null,
        coverUri: String? = null,
    ) {
        if (isTrackDownloading || tracks.isEmpty()) return
        scope.launch {
            isTrackDownloading = true
            DownloadMemoryGuard.setAlbumActive(true)
            albumDownloadCurrent = 0
            albumDownloadTotal = tracks.size
            var newlyDownloaded = 0
            var alreadyPresent = 0
            val failedTitles = mutableListOf<String>()
            val sharedCoverUri = coverUri?.takeIf { it.isNotBlank() }
            var sharedCoverBytes: ByteArray? = null
            var sharedCoverLoaded = false
            try {
                for ((index, track) in tracks.withIndex()) {
                    val artist = track.artists.joinToString(", ") { it.name }
                    downloadingTrackId = track.id
                    val existingBefore = withContext(DispatcherIO) {
                        getDownloadedTrackPath(artist, track.title, track.id, track.version)
                    }
                    var path: String? = null
                    var failure: TrackDownloadFailure? = null
                    for (attempt in 1..MAX_ALBUM_TRACK_ATTEMPTS) {
                        onStatusMessage(
                            if (existingBefore != null) {
                                "Deezer: ${index + 1}/${tracks.size} — ${track.title}: проверка существующего файла"
                            } else {
                                "Deezer: ${index + 1}/${tracks.size} — ${track.title}" +
                                    if (attempt > 1) " (временный сбой, повтор $attempt/$MAX_ALBUM_TRACK_ATTEMPTS)" else ""
                            },
                        )
                        if (existingBefore == null && sharedCoverUri != null && !sharedCoverLoaded) {
                            sharedCoverLoaded = true
                            sharedCoverBytes = try {
                                CoverImageLoader.formatCoverUrl(sharedCoverUri, 600)?.let { repository.fetchImageBytes(it) }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLogger.e("DownloadManager", "Не удалось загрузить обложку альбома: ${e.message}", e)
                                null
                            }
                        }
                        val result = ensureTrackFile(
                            version = track.version,
                            trackId = track.id,
                            trackTitle = track.title,
                            artistName = artist,
                            albumTitle = albumTitle,
                            year = year,
                            coverUri = sharedCoverUri ?: track.coverUri,
                            coverBytesOverride = sharedCoverBytes,
                            skipCoverFetch = sharedCoverUri != null,
                            notifyDownloadChanged = false,
                            expectedDurationMs = track.durationMs,
                        )
                        if (result is SavedTrack) {
                            path = result.path
                            failure = null
                            break
                        }
                        failure = result as TrackDownloadFailure
                        AppLogger.e(
                            "DownloadManager",
                            "Альбом «$albumTitle»: ${track.id} (${track.title}), попытка $attempt: ${failure.message}",
                        )
                        if (!failure.retryable || attempt == MAX_ALBUM_TRACK_ATTEMPTS) break
                        onStatusMessage("Deezer: ${track.title}: ${failure.message}. Один повтор…")
                        delay(750L)
                    }
                    when {
                        path == null -> failedTitles += "${track.title}: ${failure?.message ?: "ошибка"}"
                        existingBefore != null && path == existingBefore -> alreadyPresent++
                        else -> newlyDownloaded++
                    }
                    albumDownloadCurrent = index + 1
                }
                incrementDownloadVersion()
                onStatusMessage(
                    buildAlbumDownloadSummary(albumTitle, newlyDownloaded, alreadyPresent, failedTitles),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                AppLogger.e("DownloadManager", "OOM при скачивании альбома «$albumTitle»", e)
                onError("Недостаточно памяти при скачивании альбома. Текущий трек не сохранён.")
            } catch (e: Exception) {
                onError("Ошибка скачивания альбома: ${e.message ?: e.toString()}")
            } finally {
                DownloadMemoryGuard.setAlbumActive(false)
                isTrackDownloading = false
                downloadingTrackId = null
                // Итоговый прогресс остаётся на экране до следующей операции.
            }
        }
    }

    fun deleteTrack(
        trackId: String,
        trackTitle: String,
        artistName: String,
        exactFilePath: String? = null,
        removePlaylistEntries: Boolean = true
    ) {
        scope.launch {
            try {
                val cleanArtist = artistName.trim()
                val cleanTitle = trackTitle.trim()

                val resolvedPath = withContext(DispatcherIO) {
                    when {
                        exactFilePath != null -> exactFilePath
                        trackId.startsWith("local:") -> trackId.removePrefix("local:")
                        isLocalTrackId(trackId) -> trackId
                        localFileExists(trackId) -> trackId
                        else -> {
                            localTrackResolver.findLocalTrackFile(
                                trackId = trackId,
                                artist = cleanArtist,
                                title = cleanTitle,
                                selectedQuality = getSelectedQuality(),
                                version = findTrackInfo?.invoke(trackId)?.version,
                            )
                        }
                    }
                }

                val playingFilePath = getPlayingFilePath()?.removePrefix("local:")
                val localPath = resolvedPath ?: if (
                    (getPlayingTrackId() == trackId || getPlayingTrackId()?.removePrefix("local:") == trackId.removePrefix("local:")) &&
                    playingFilePath != null && withContext(DispatcherIO) { localFileExists(playingFilePath) }
                ) {
                    playingFilePath
                } else null

                val playingId = getPlayingTrackId()
                val isPlayingCurrent = (playingId != null && (
                    playingId == trackId ||
                    playingId.removePrefix("local:") == trackId.removePrefix("local:") ||
                    (localPath != null && (playingId == localPath || playingId.removePrefix("local:") == localPath))
                )) || (playingFilePath != null && (
                    playingFilePath == trackId ||
                    playingFilePath == trackId.removePrefix("local:") ||
                    (localPath != null && playingFilePath == localPath)
                ))

                // Если трек сейчас играет, останавливаем его воспроизведение перед удалением файла с диска
                if (localPath.isNullOrBlank()) {
                    onError("Не удалось однозначно определить файл. Выберите его в «Скачанном».")
                    return@launch
                }
                if (isPlayingCurrent) {
                    onStopPlayback()
                }

                val success = withContext(DispatcherIO) {
                    deleteTrackFile(
                        basePath = "",
                        artist = cleanArtist,
                        trackTitle = cleanTitle,
                        localFilePath = localPath
                    )
                }

                if (success) {
                    trackLoudnessStore?.removeTrack(localPath, cleanArtist, cleanTitle)
                    LocalTrackResolver.invalidateAllCaches()
                    downloadVersion++
                    onTrackDeleted?.invoke(trackId, isPlayingCurrent, removePlaylistEntries)
                    onError("🗑️ Трек удален с диска: $cleanTitle")
                } else {
                    onError("Не удалось найти или удалить файл на диске: $cleanTitle")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("Ошибка при удалении трека: ${e.message}")
            }
        }
    }

    fun clearPlaylistsCache() {
        scope.launch {
            try {
                val storagePath = getMusicStoragePath()
                val count = withContext(DispatcherIO) {
                    io.github.audiz.clearPlaylistsCache(storagePath)
                }
                onStorageStatusMessage("✅ Кеш плейлистов очищен ($count файлов удалено)")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStorageStatusMessage("❌ Ошибка очистки кеша: ${e.message}")
            }
        }
    }

    fun clearAllDownloadedMusic() {
        scope.launch {
            try {
                onStopPlayback()
                val storagePath = getMusicStoragePath()
                val count = withContext(DispatcherIO) {
                    io.github.audiz.clearAllDownloadedMusic(storagePath)
                }
                localTrackResolver.invalidateCache()
                downloadVersion++
                onAllTracksCleared?.invoke()
                onStorageStatusMessage("✅ Удалено скачанных треков: $count шт.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onStorageStatusMessage("❌ Ошибка удаления музыки: ${e.message}")
            }
        }
    }

    fun sanitizeKeepSpaces(input: String): String = LocalTrackResolver.sanitizeKeepSpaces(input)

    /**
     * Проверка по индексу новых и старых загрузок
     */
    fun isTrackDownloaded(
        artistName: String, trackTitle: String, trackId: String? = null, version: String? = null,
    ): Boolean {
        @Suppress("UNUSED_VARIABLE")
        val refresh = downloadVersion
        return localTrackResolver.isTrackDownloaded(artistName, trackTitle, trackId, version)
    }

    fun getDownloadedTrackPath(
        artistName: String, trackTitle: String, trackId: String? = null, version: String? = null,
    ): String? = localTrackResolver.getDownloadedTrackPath(artistName, trackTitle, version, trackId, getSelectedQuality())

    // A manual download and the 80% threshold can race. Recheck the file inside the same lock.
    private val saveLocks = Array(32) { Mutex() }

    suspend fun ensureTrackFile(
        trackId: String,
        trackTitle: String,
        artistName: String,
        batchInfo: BatchTrackDownloadInfo? = null,
        albumTitle: String? = null,
        year: String? = null,
        coverUri: String? = null,
        coverBytesOverride: ByteArray? = null,
        skipCoverFetch: Boolean = false,
        notifyDownloadChanged: Boolean = true,
        expectedDurationMs: Long = 0L,
        version: String? = null,
        requireTrackId: Boolean = false,
        cloudSave: CloudSave = CloudSave.AUTO,
    ): TrackDownloadResult {
        val key = downloadKey(trackId)
        val lock = saveLocks[trackId.hashCode().mod(saveLocks.size)]
        lock.lock()
        return try {
            if (key != downloadKey(trackId)) return TrackDownloadFailure("Версия изменилась. Повторите загрузку")
            if (trackId.startsWith("spotify:")) return TrackDownloadFailure("Spotify не поддерживает скачивание")
            val quality = getSelectedQuality()
            val info = findTrackInfo?.invoke(trackId)
            val duration = expectedDurationMs.takeIf { it > 0 } ?: info?.durationMs ?: 0L
            val cleanArtist = artistName.trim()
            val cleanTitle = LocalTrackResolver.formatTrackTitle(trackTitle, version ?: info?.version)
            val existing = withContext(DispatcherIO) {
                val path = if (requireTrackId) {
                    localTrackResolver.getDownloadedTrackPathById(trackId)
                } else {
                    localTrackResolver.findLocalTrackFile(trackId, cleanArtist, cleanTitle, quality)
                } ?: return@withContext null
                val check = inspectLocalAudioFile(path)
                val error = audioDurationMismatchError(duration, check.durationMs)
                if (check.isValid && error == null) SavedTrack(path, alreadyPresent = true)
                else TrackDownloadFailure("${check.error ?: error ?: "Файл не прошёл проверку"}. Файл не удалён.")
            }
            if (existing != null) return existing
            if (isLocalTrackId(trackId)) return TrackDownloadFailure("Файл отсутствует на диске")
            val cloudId = SoundCloud.selected(trackId)
            val youtube = repository.youtubeDownload(trackId)
            val tags = resolveTags(
                trackId, cleanTitle, cleanArtist, albumTitle, year, coverUri, coverBytesOverride, skipCoverFetch,
            )
            val savedPath = if (cloudId != null) {
                writer.saveSoundCloud(trackId, cloudId, tags, key, cloudSave)
            } else if (youtube != null) {
                writer.saveYoutube(trackId, youtube, tags, key, duration, onSavedLoudness = { path, db ->
                    trackLoudnessStore?.recordSavedTrack(path, cleanArtist, cleanTitle, db)
                })
            } else {
                val audioData = if (batchInfo != null && canUseBatchLink(trackId)) {
                    repository.downloadTrackAudioFromInfo(batchInfo)
                } else {
                    repository.downloadTrackAudio(trackId, quality = quality)
                }
                val tagged = tags.prepare(audioData)
                if (key != downloadKey(trackId)) return TrackDownloadFailure("Версия изменилась. Повторите загрузку")
                withContext(DispatcherIO) {
                    writer.savePrepared(trackId, cleanArtist, cleanTitle, tagged.extension, tagged.bytes, key, duration)
                }.also { path ->
                    trackLoudnessStore?.recordSavedTrack(
                        path, cleanArtist, cleanTitle, audioData.loudnessDb, info?.originalLoudness(trackId),
                    )
                }
            }
            if (notifyDownloadChanged) downloadVersion++
            if (getPlayingTrackId() == trackId && key == downloadKey(trackId)) onUpdatePlayingFilePath(savedPath)
            SavedTrack(savedPath, alreadyPresent = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            TrackDownloadFailure("Недостаточно памяти для обработки файла")
        } catch (e: Exception) {
            downloadFailure(e)
        } finally {
            lock.unlock()
        }
    }

    /**
     * ⚡ Запрос ссылок аудиопотоков батчем (порциями до 10 треков)
     */
    suspend fun getBatchTrackDownloadInfo(trackIds: List<String>): Map<String, BatchTrackDownloadInfo> {
        val quality = getSelectedQuality()
        val regularTrackIds = trackIds.filter(::canUseBatchLink)
        if (regularTrackIds.isEmpty()) return emptyMap()
        return repository.getBatchTrackDownloadInfo(regularTrackIds, quality = quality)
    }

    fun saveTrackToCustomFolder(
        track: FullTrackInfo,
        targetDirectory: String,
        customFileName: String? = null,
        onComplete: ((String?) -> Unit)? = null
    ) = exportTrack(track, targetDirectory, true, customFileName, onComplete)

    fun saveTrackToFilePath(
        track: FullTrackInfo,
        targetFilePath: String,
        onComplete: ((String?) -> Unit)? = null
    ) = exportTrack(track, targetFilePath, false, null, onComplete)

    private fun exportTrack(
        track: FullTrackInfo, target: String, folder: Boolean, customName: String?, onComplete: ((String?) -> Unit)?,
    ) {
        scope.launch {
            val saved = try {
                val artist = track.artists.joinToString { it.name }.trim()
                val title = LocalTrackResolver.formatTrackTitle(track.title, track.version)
                val quality = getSelectedQuality()
                val source = withContext(DispatcherIO) {
                    localTrackResolver.findLocalTrackFile(track.id, artist, title, quality)
                        ?: getPlayingFilePath()?.removePrefix("local:")?.takeIf {
                            getPlayingTrackId() == track.id && localFileExists(it)
                        }
                }
                onStatusMessage("Сохранение — $title")
                val key = downloadKey(track.id)
                val youtube = if (source == null) repository.youtubeDownload(track.id) else null
                fun exportPath(ext: String): String {
                    if (!folder) return withAudioExtension(target, ext)
                    val name = customName?.trim()?.takeIf(String::isNotEmpty)
                        ?: if (artist.isEmpty()) title else "$artist — $title"
                    return "$target/${sanitizeKeepSpaces(withAudioExtension(name, ext))}"
                }
                withContext(DispatcherIO) {
                    if (source != null) {
                        val path = exportPath(source.substringAfterLast('.', "mp3"))
                        check(!localFileExists(path)) { "Файл уже существует — $path" }
                        return@withContext copyFileToDirectPath(source, path)
                    }
                    check(!track.isLocal) { "Исходный файл отсутствует" }
                    val tags = resolveTags(
                        track.id, title, artist, track.albums.firstOrNull()?.title,
                        track.albums.firstOrNull()?.year?.toString(), track.coverUri,
                    )
                    SoundCloud.selected(track.id)?.let { cloudId ->
                        return@withContext writer.saveSoundCloud(track.id, cloudId, tags, key, exportPath = ::exportPath)
                    }
                    if (youtube != null) {
                        return@withContext writer.saveYoutube(
                            track.id, youtube, tags, key, track.durationMs, ::exportPath,
                        )
                    }
                    val prepared = tags.prepare(repository.downloadTrackAudio(track.id, quality = quality))
                    val path = exportPath(prepared.extension)
                    check(path == target || !localFileExists(path)) { "Файл уже существует — $path" }
                    saveFileToDirectPath(path, prepared.bytes)
                }.also { onStatusMessage(if (it != null) "Сохранено — $it" else "Не удалось сохранить файл") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(downloadFailure(e).message)
                null
            }
            onComplete?.invoke(saved)
        }
    }

    private suspend fun AudioTags.prepare(audio: io.github.audiz.models.DownloadedTrackAudio) =
        AudioMetadataTagger.prepareFile(
            audio.result, DownloadedAudioWriter.fileExtension(audio), title, artist, album, year, cover,
        )

    private suspend fun resolveTags(
        trackId: String,
        cleanTitle: String,
        cleanArtist: String,
        albumTitle: String? = null,
        year: String? = null,
        coverUri: String? = null,
        coverBytesOverride: ByteArray? = null,
        skipCoverFetch: Boolean = false,
    ): AudioTags {
        val info = findTrackInfo?.invoke(trackId)
        var effectiveCoverUri = coverUri ?: info?.coverUri
        var effectiveAlbum = albumTitle ?: info?.albums?.firstOrNull()?.title
        var effectiveYear = year ?: info?.albums?.firstOrNull()?.year?.toString()

        if (effectiveCoverUri == null && getPlayingTrackId() == trackId) {
            effectiveCoverUri = getPlayingTrackCoverUrl?.invoke()
        }

        // У Deezer-треков (dz:) нет карточки в Яндекс API — пропускаем запрос деталей
        if (effectiveCoverUri == null && !skipCoverFetch && trackId.substringBefore(':').toLongOrNull() != null
        ) {
            try {
                val details = repository.getTracksDetails(listOf(trackId))
                val fetched = details.result.firstOrNull()
                if (fetched != null) {
                    effectiveCoverUri = fetched.coverUri
                    if (effectiveAlbum == null) effectiveAlbum = fetched.albums.firstOrNull()?.title
                    if (effectiveYear == null) effectiveYear = fetched.albums.firstOrNull()?.year?.toString()
                }
            } catch (e: Exception) { if (e is CancellationException) throw e }
        }

        val coverBytes = if (skipCoverFetch) {
            coverBytesOverride
        } else {
            coverBytesOverride ?: effectiveCoverUri?.let { uri ->
                val url = CoverImageLoader.formatCoverUrl(uri, 600)
                if (url != null) repository.fetchImageBytes(url) else null
            }
        }

        return AudioTags(cleanTitle, cleanArtist, effectiveAlbum, effectiveYear, coverBytes)
    }
}

private val audioExtensions = setOf("mp3", "mp4", "m4a", "aac", "flac", "webm", "ogg", "opus", "wav")

internal fun withAudioExtension(path: String, extension: String): String {
    val current = path.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "")
    return when {
        current.equals(extension, ignoreCase = true) -> path
        current.lowercase() in audioExtensions -> path.substringBeforeLast('.') + ".$extension"
        else -> "$path.$extension"
    }
}

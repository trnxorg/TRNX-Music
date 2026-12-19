package io.github.audiz.stream

import io.github.audiz.api.youtubeDownload
import io.github.audiz.api.readAudioRange
import io.github.audiz.player.downloadKey
import io.github.audiz.fckcensor.TorrentRegistry
import io.github.audiz.torrent.TorrentStreamSession
import io.github.audiz.player.DownloadedAudioWriter
import io.github.audiz.sanitizeDirName
import io.github.audiz.saveVerifiedTrackFile
import io.github.audiz.api.MusicRepository
import io.github.audiz.localFileExists
import io.github.audiz.models.TrackStreamMeta
import kotlinx.coroutines.*
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import io.github.audiz.util.AppLogger

actual object LocalStreamProxy {
    @Volatile private var isStarted: Boolean = false
    @Volatile private var repository: MusicRepository? = null
    @Volatile private var getMusicStoragePathFunc: (() -> String)? = null
    @Volatile private var isRecordToDiskFunc: (() -> Boolean)? = null
    @Volatile private var onTrackSavedCallback: ((trackId: String, filePath: String) -> Unit)? = null
    @Volatile private var onStreamReadFailedCallback: ((trackId: String) -> Unit)? = null
    @Volatile private var onStreamInitFailedCallback: ((trackId: String, errorMessage: String?) -> Unit)? = null
    @Volatile private var onStreamMetaResolvedCallback: ((trackId: String, meta: TrackStreamMeta) -> Unit)? = null

    private val proxyScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private val activeSessions = ConcurrentHashMap<String, AndroidStreamSession>()

    actual fun start(
        repository: MusicRepository,
        getMusicStoragePath: () -> String,
        isRecordToDisk: () -> Boolean,
        onTrackSaved: ((trackId: String, filePath: String) -> Unit)?,
        onStreamReadFailed: ((trackId: String) -> Unit)?,
        onStreamInitFailed: ((trackId: String, errorMessage: String?) -> Unit)?,
        onStreamMetaResolved: ((trackId: String, meta: TrackStreamMeta) -> Unit)?,
    ) {
        this.repository = repository
        this.getMusicStoragePathFunc = getMusicStoragePath
        this.isRecordToDiskFunc = isRecordToDisk
        this.onTrackSavedCallback = onTrackSaved
        this.onStreamReadFailedCallback = onStreamReadFailed
        this.onStreamInitFailedCallback = onStreamInitFailed
        this.onStreamMetaResolvedCallback = onStreamMetaResolved
        this.isStarted = true
        AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy] Android LocalStreamProxy активирован (Media3 DataSource)")
    }

    actual fun stop() {
        isStarted = false
        repository = null
        onStreamReadFailedCallback = null
        onStreamInitFailedCallback = null
        onStreamMetaResolvedCallback = null
        activeDownloadJobs.values.forEach { it.cancel() }
        activeDownloadJobs.clear()
        activeSessions.values.forEach { it.close() }
        activeSessions.clear()
        AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy] Android LocalStreamProxy остановлен")
    }

    actual fun isRunning(): Boolean = isStarted && repository != null

    actual suspend fun preloadTrack(trackId: String, quality: String): String {
        val repo = repository ?: return ""
        return try {
            val meta = repo.getTrackStreamMeta(trackId, quality)
            val cleanTrackId = trackId.removePrefix("local:")
            onStreamMetaResolvedCallback?.invoke(cleanTrackId, meta)
            val rawExt = meta.codec.substringBefore("-")
            val ext = if (rawExt.equals("aac", ignoreCase = true)) "m4a" else rawExt
            "yamusic-stream://stream/$cleanTrackId.$ext?quality=$quality"
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ""
        }
    }

    actual fun onTrackCompleted(trackId: String, quality: String) {
        // Android использует Media3 DataSource
    }

    actual fun invalidateSession(trackId: String) {
        val cleanTrackId = trackId.removePrefix("local:")
        activeSessions.remove(cleanTrackId)?.close()
        activeSessions.remove(trackId)?.close()
    }

    actual fun invalidateAllSessions() {
        activeSessions.values.forEach { it.close() }
        activeSessions.clear()
    }

    actual fun getStreamUrl(trackId: String, quality: String, title: String, artist: String): String {
        val cleanTrackId = trackId.removePrefix("local:")
        val ext = if (quality == "2") "flac" else "m4a"
        val encTitle = encodeParam(title)
        val encArtist = encodeParam(artist)
        return "yamusic-stream://stream/$cleanTrackId.$ext?quality=$quality&title=$encTitle&artist=$encArtist"
    }

    fun createStreamSession(
        trackId: String,
        quality: String,
        title: String,
        artist: String
    ): AndroidStreamSession? {
        val repo = repository ?: return null
        val key = downloadKey(trackId)
        val remove: (AndroidStreamSession) -> Unit = { activeSessions.remove(trackId, it) }
        val session = if (TorrentRegistry.has(trackId) || TorrentRegistry.isTorrentTrackId(trackId)) {
            TorrentStreamSession(trackId, remove)
        } else HttpStreamSession(
            onClosed = remove,
            repository = repo,
            trackId = trackId,
            quality = quality,
            onStreamReadFailed = { onStreamReadFailedCallback?.invoke(trackId) },
            onStreamInitFailed = { msg -> onStreamInitFailedCallback?.invoke(trackId, msg) },
            onMetaLoaded = { meta ->
                if (key == downloadKey(trackId)) {
                    onStreamMetaResolvedCallback?.invoke(trackId, meta)
                    repo.onPlaybackStreamMeta?.invoke(trackId, meta)
                }
                if (isRecordToDiskFunc?.invoke() == true && key == downloadKey(trackId)) {
                    triggerBackgroundSave(meta, trackId, quality, title, artist, key)
                }
            }
        )
        activeSessions.put(trackId, session)?.close()
        return session
    }

    private fun triggerBackgroundSave(
        meta: TrackStreamMeta,
        trackId: String,
        quality: String,
        title: String,
        artist: String,
        key: String?,
    ) {
        val saveKey = "save:$trackId:$quality:$key"
        if (activeDownloadJobs.containsKey(saveKey)) return

        // Отменяем фоновые сохранения предыдущих треков для экономии сети
        activeDownloadJobs.forEach { (key, oldJob) ->
            if (key != saveKey) {
                oldJob.cancel()
                activeDownloadJobs.remove(key)
            }
        }

        val job = proxyScope.launch {
            try {
                val storagePath = getMusicStoragePathFunc?.invoke() ?: return@launch
                val basePath = "$storagePath/${io.github.audiz.player.DownloadPlatform.of(trackId).folder}"
                val rawExt = meta.codec.substringBefore("-")
                val ext = if (rawExt.equals("aac", ignoreCase = true)) "m4a" else rawExt
                val cleanArtist = artist.trim()
                val label = if (key == null) title.trim() else "${title.trim()} [$key]"
                val fullFileName = DownloadedAudioWriter.fileName(cleanArtist, label, ext)
                val finalPath = "$basePath/${sanitizeDirName(cleanArtist.ifBlank { "Unknown Artist" })}/$fullFileName"
                if (localFileExists(finalPath)) {
                    AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy Android] Трек уже сохранен на диске: $finalPath")
                    onTrackSavedCallback?.invoke(trackId, finalPath)
                    return@launch
                }
                val resolvedElsewhere = io.github.audiz.resolveLocalPath(finalPath)
                if (resolvedElsewhere != finalPath && localFileExists(resolvedElsewhere)) {
                    AppLogger.d("LocalStreamProxy", "⏭️ [StreamProxy Android] Дубликат пропущен: $resolvedElsewhere")
                    onTrackSavedCallback?.invoke(trackId, resolvedElsewhere)
                    return@launch
                }

                val repo = repository ?: return@launch
                if (repo.youtubeDownload(trackId) != null) {
                    val resolver = io.github.audiz.player.LocalTrackResolver { storagePath }
                    val previous = resolver.findLocalTrackFile(trackId, cleanArtist, title.trim(), quality)
                    if (key != downloadKey(trackId)) return@launch
                    val path = previous ?: DownloadedAudioWriter(repo, resolver) { null }
                        .recordYoutube(trackId, title.trim(), cleanArtist, null)
                    if (path != null && key == downloadKey(trackId)) onTrackSavedCallback?.invoke(trackId, path)
                    return@launch
                }
                val totalSize = meta.totalSizeBytes
                if (totalSize <= 0L) return@launch

                AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy Android] Старт фонового сохранения трека: $fullFileName")
                val tempFile = File.createTempFile("ya_save_", ".$ext").apply {
                    setReadable(true, true)
                    setWritable(true, true)
                }
                try {

                    val chunkSize = 512 * 1024L
                    var pos = 0L

                    FileOutputStream(tempFile).use { fos ->
                        while (pos < totalSize && isActive) {
                            val end = minOf(pos + chunkSize - 1L, totalSize - 1L)
                            fos.write(repo.readAudioRange(meta, pos, end))
                            pos = end + 1L
                        }
                    }

                    if (isActive && tempFile.length() == totalSize) {
                        val bytes = tempFile.readBytes()
                        val saved = saveVerifiedTrackFile(basePath, cleanArtist, fullFileName, bytes)
                        if (saved.isValid && key == downloadKey(trackId)) {
                            onTrackSavedCallback?.invoke(trackId, saved.path)
                        }
                    }
                } finally {
                    tempFile.delete()
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                AppLogger.e("LocalStreamProxy", "⚡ [StreamProxy Android] Ошибка фонового сохранения трека: ${e.message}", e)
            } finally {
                activeDownloadJobs.remove(saveKey)
            }
        }
        activeDownloadJobs[saveKey] = job
    }

    private fun encodeParam(s: String): String {
        return try {
            URLEncoder.encode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }

    fun decodeParam(s: String): String {
        return try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }
}

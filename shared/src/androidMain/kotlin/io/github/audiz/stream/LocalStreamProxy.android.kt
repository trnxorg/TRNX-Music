package io.github.audiz.stream

import io.github.audiz.api.MusicRepository
import io.github.audiz.api.decryptAesCtrChunk
import io.github.audiz.localFileExists
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.sanitizeKeepSpaces
import io.github.audiz.saveTrackFile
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
    @Volatile private var isRecordOnlyListenedFunc: (() -> Boolean)? = null
    @Volatile private var onTrackSavedCallback: ((trackId: String, filePath: String) -> Unit)? = null
    @Volatile private var onStreamReadFailedCallback: ((trackId: String) -> Unit)? = null
    @Volatile private var onStreamInitFailedCallback: ((trackId: String, errorMessage: String?) -> Unit)? = null
    @Volatile private var onStreamMetaResolvedCallback: ((trackId: String, meta: TrackStreamMeta) -> Unit)? = null

    private data class PendingSaveMeta(
        val meta: TrackStreamMeta,
        val title: String,
        val artist: String,
    )

    private val proxyScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private val activeSessions = ConcurrentHashMap<String, AndroidStreamSession>()
    private val recentMetaByKey = ConcurrentHashMap<String, PendingSaveMeta>()

    actual fun start(
        repository: MusicRepository,
        getMusicStoragePath: () -> String,
        isRecordToDisk: () -> Boolean,
        isRecordOnlyListened: () -> Boolean,
        onTrackSaved: ((trackId: String, filePath: String) -> Unit)?,
        onStreamReadFailed: ((trackId: String) -> Unit)?,
        onStreamInitFailed: ((trackId: String, errorMessage: String?) -> Unit)?,
        onStreamMetaResolved: ((trackId: String, meta: TrackStreamMeta) -> Unit)?,
    ) {
        this.repository = repository
        this.getMusicStoragePathFunc = getMusicStoragePath
        this.isRecordToDiskFunc = isRecordToDisk
        this.isRecordOnlyListenedFunc = isRecordOnlyListened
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
        isRecordOnlyListenedFunc = null
        onStreamReadFailedCallback = null
        onStreamInitFailedCallback = null
        onStreamMetaResolvedCallback = null
        activeDownloadJobs.values.forEach { it.cancel() }
        activeDownloadJobs.clear()
        activeSessions.values.forEach { it.close() }
        activeSessions.clear()
        recentMetaByKey.clear()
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
        if (isRecordToDiskFunc?.invoke() != true) return
        val cleanTrackId = trackId.removePrefix("local:")
        val pending = recentMetaByKey["$cleanTrackId:$quality"]
            ?: recentMetaByKey.entries.firstOrNull { it.key.startsWith("$cleanTrackId:") }?.value
            ?: return
        triggerBackgroundSave(pending.meta, cleanTrackId, quality, pending.title, pending.artist)
    }

    actual fun invalidateSession(trackId: String) {
        val cleanTrackId = trackId.removePrefix("local:")
        activeSessions.remove(cleanTrackId)?.close()
        activeSessions.remove(trackId)?.close()
        val prefix = "$cleanTrackId:"
        recentMetaByKey.keys.removeAll { it.startsWith(prefix) }
    }

    actual fun invalidateAllSessions() {
        activeSessions.values.forEach { it.close() }
        activeSessions.clear()
        recentMetaByKey.clear()
    }

    actual fun getStreamUrl(trackId: String, quality: String, title: String, artist: String): String {
        val cleanTrackId = trackId.removePrefix("local:")
        val ext = if (quality == "2" && !io.github.audiz.external.isExternalTrackId(cleanTrackId)) "flac" else "m4a"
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
        val session = AndroidStreamSession(
            repository = repo,
            trackId = trackId,
            quality = quality,
            onStreamReadFailed = { onStreamReadFailedCallback?.invoke(trackId) },
            onStreamInitFailed = { msg -> onStreamInitFailedCallback?.invoke(trackId, msg) },
            onMetaLoaded = { meta ->
                onStreamMetaResolvedCallback?.invoke(trackId, meta)
                val cleanTrackId = trackId.removePrefix("local:")
                if (recentMetaByKey.size >= 8) recentMetaByKey.clear()
                recentMetaByKey["$cleanTrackId:$quality"] = PendingSaveMeta(meta, title, artist)
                if (isRecordToDiskFunc?.invoke() == true && isRecordOnlyListenedFunc?.invoke() != true) {
                    triggerBackgroundSave(meta, trackId, quality, title, artist)
                }
            }
        )
        activeSessions.put(trackId, session)?.close()
        return session
    }

    fun releaseStreamSession(trackId: String) {
        activeSessions.remove(trackId)?.close()
    }

    private fun triggerBackgroundSave(
        meta: TrackStreamMeta,
        trackId: String,
        quality: String,
        title: String,
        artist: String
    ) {
        val saveKey = "save:$trackId:$quality"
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
                val qualityFolder = when {
                    io.github.audiz.external.isSoundCloudTrackId(trackId) -> "SoundCloud"
                    io.github.audiz.external.isYouTubeTrackId(trackId) -> "YouTube"
                    quality == "2" -> "HQ"
                    else -> "LQ"
                }
                val basePath = "$storagePath/$qualityFolder"
                val rawExt = meta.codec.substringBefore("-")
                val ext = if (rawExt.equals("aac", ignoreCase = true)) "m4a" else rawExt
                val cleanArtist = artist.trim()
                val cleanTitle = title.trim()
                val fullFileName = sanitizeKeepSpaces(if (cleanArtist.isNotEmpty()) {
                    "$cleanArtist — $cleanTitle.$ext"
                } else {
                    "$cleanTitle.$ext"
                })

                val finalPath = "$basePath/${sanitizeKeepSpaces(cleanArtist)}/$fullFileName"
                if (localFileExists(finalPath)) {
                    AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy Android] Трек уже сохранен на диске: $finalPath")
                    onTrackSavedCallback?.invoke(trackId, finalPath)
                    return@launch
                }
                val resolvedElsewhere = io.github.audiz.resolveLocalPath(finalPath)
                if (resolvedElsewhere != finalPath && localFileExists(resolvedElsewhere)) {
                    val isHqUpgrade = qualityFolder == "HQ" && !resolvedElsewhere.replace('\\', '/').contains("/HQ/", ignoreCase = true)
                    if (!isHqUpgrade) {
                        AppLogger.d("LocalStreamProxy", "⏭️ [StreamProxy Android] Дубликат пропущен: $resolvedElsewhere")
                        onTrackSavedCallback?.invoke(trackId, resolvedElsewhere)
                        return@launch
                    }
                }

                val repo = repository ?: return@launch
                val totalSize = meta.totalSizeBytes
                if (totalSize <= 0L) return@launch

                AppLogger.d("LocalStreamProxy", "⚡ [StreamProxy Android] Старт фонового сохранения трека: $fullFileName")
                val tempFile = File.createTempFile("ya_save_", ".$ext").apply {
                    setReadable(true, true)
                    setWritable(true, true)
                }
                tempFile.deleteOnExit()

                val chunkSize = 512 * 1024L
                var pos = 0L

                FileOutputStream(tempFile).use { fos ->
                    while (pos < totalSize && isActive) {
                        val end = minOf(pos + chunkSize - 1L, totalSize - 1L)
                        val enc = repo.fetchEncryptedRange(meta.directUrl, pos, end)
                        val dec = decryptAesCtrChunk(enc, meta.aesKey, pos)
                        fos.write(dec)
                        pos = end + 1L
                    }
                }

                if (isActive && tempFile.length() == totalSize) {
                    val bytes = tempFile.readBytes()
                    saveTrackFile(basePath, cleanArtist, fullFileName, bytes)
                    AppLogger.i("LocalStreamProxy", "⚡ [StreamProxy Android] Трек успешно сохранен на диск в фоне: $finalPath")
                    onTrackSavedCallback?.invoke(trackId, finalPath)
                }
                tempFile.delete()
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

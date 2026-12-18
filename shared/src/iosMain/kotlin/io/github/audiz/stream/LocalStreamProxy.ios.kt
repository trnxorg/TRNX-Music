package io.github.audiz.stream

import io.github.audiz.api.MusicRepository
import io.github.audiz.api.decryptAesCtrChunk
import io.github.audiz.core.CoreLogger
import io.github.audiz.localFileExists
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.sanitizeKeepSpaces
import io.github.audiz.saveTrackFile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.*
import kotlin.concurrent.Volatile
import platform.Foundation.*

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual object LocalStreamProxy {
    private val stateLock = NSLock()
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

    private val proxyScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val activeDownloadJobs = mutableMapOf<String, Job>()
    private val recentMetaByKey = mutableMapOf<String, PendingSaveMeta>()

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
        stateLock.lock()
        try {
            this.repository = repository
            this.getMusicStoragePathFunc = getMusicStoragePath
            this.isRecordToDiskFunc = isRecordToDisk
            this.isRecordOnlyListenedFunc = isRecordOnlyListened
            this.onTrackSavedCallback = onTrackSaved
            this.onStreamReadFailedCallback = onStreamReadFailed
            this.onStreamInitFailedCallback = onStreamInitFailed
            this.onStreamMetaResolvedCallback = onStreamMetaResolved
            this.isStarted = true
            CoreLogger.i("LocalStreamProxy", "iOS LocalStreamProxy активирован (AVAssetResourceLoaderDelegate)")
        } finally {
            stateLock.unlock()
        }
    }

    actual fun stop() {
        val jobsToCancel: List<Job>
        stateLock.lock()
        try {
            isStarted = false
            repository = null
            isRecordOnlyListenedFunc = null
            onStreamReadFailedCallback = null
            onStreamInitFailedCallback = null
            onStreamMetaResolvedCallback = null
            jobsToCancel = activeDownloadJobs.values.toList()
            activeDownloadJobs.clear()
            recentMetaByKey.clear()
            CoreLogger.d("LocalStreamProxy", "iOS LocalStreamProxy остановлен")
        } finally {
            stateLock.unlock()
        }
        jobsToCancel.forEach { it.cancel() }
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
        val pending = stateLock.let { lock ->
            lock.lock()
            try {
                recentMetaByKey["$cleanTrackId:$quality"]
                    ?: recentMetaByKey.entries.firstOrNull { it.key.startsWith("$cleanTrackId:") }?.value
            } finally {
                lock.unlock()
            }
        } ?: return
        triggerBackgroundSave(pending.meta, cleanTrackId, quality, pending.title, pending.artist)
    }

    actual fun invalidateSession(trackId: String) {
        val prefix = "${trackId.removePrefix("local:")}:"
        stateLock.lock()
        try {
            recentMetaByKey.keys.filter { it.startsWith(prefix) }.forEach { recentMetaByKey.remove(it) }
        } finally {
            stateLock.unlock()
        }
    }

    actual fun invalidateAllSessions() {
        stateLock.lock()
        try {
            recentMetaByKey.clear()
        } finally {
            stateLock.unlock()
        }
    }

    actual fun getStreamUrl(trackId: String, quality: String, title: String, artist: String): String {
        val cleanTrackId = trackId.removePrefix("local:")
        val ext = if (quality == "2" && !io.github.audiz.external.isExternalTrackId(cleanTrackId)) "flac" else "m4a"
        val encTitle = encodeQueryParam(title)
        val encArtist = encodeQueryParam(artist)
        return "yamusic-stream://stream/$cleanTrackId.$ext?quality=$quality&title=$encTitle&artist=$encArtist"
    }

    fun createResourceLoaderDelegate(
        trackId: String,
        quality: String,
        title: String,
        artist: String
    ): AudioResourceLoaderDelegate? {
        val repo = repository ?: return null
        return AudioResourceLoaderDelegate(
            repository = repo,
            trackId = trackId,
            quality = quality,
            onStreamReadFailed = { onStreamReadFailedCallback?.invoke(trackId) },
            onStreamInitFailed = { msg -> onStreamInitFailedCallback?.invoke(trackId, msg) },
            onMetaLoaded = { meta ->
                onStreamMetaResolvedCallback?.invoke(trackId, meta)
                val cleanTrackId = trackId.removePrefix("local:")
                stateLock.lock()
                try {
                    if (recentMetaByKey.size >= 8) recentMetaByKey.clear()
                    recentMetaByKey["$cleanTrackId:$quality"] = PendingSaveMeta(meta, title, artist)
                } finally {
                    stateLock.unlock()
                }
                if (isRecordToDiskFunc?.invoke() == true && isRecordOnlyListenedFunc?.invoke() != true) {
                    triggerBackgroundSave(meta, trackId, quality, title, artist)
                }
            }
        )
    }

    private fun encodeQueryParam(param: String): String {
        return (param as platform.Foundation.NSString).stringByAddingPercentEncodingWithAllowedCharacters(
            NSCharacterSet.URLQueryAllowedCharacterSet
        ) ?: param
    }

    private fun triggerBackgroundSave(
        meta: TrackStreamMeta,
        trackId: String,
        quality: String,
        title: String,
        artist: String
    ) {
        val saveKey = "save:$trackId:$quality"
        val jobsToCancel = mutableListOf<Job>()
        stateLock.lock()
        try {
            if (activeDownloadJobs.containsKey(saveKey)) return
            val it = activeDownloadJobs.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.key != saveKey) {
                    jobsToCancel.add(entry.value)
                    it.remove()
                }
            }
        } finally {
            stateLock.unlock()
        }
        jobsToCancel.forEach { it.cancel() }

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

                val finalPath = "$basePath/$cleanArtist/$fullFileName"
                if (localFileExists(finalPath)) {
                    CoreLogger.d("LocalStreamProxy", "Трек уже сохранен на диске: $finalPath")
                    onTrackSavedCallback?.invoke(trackId, finalPath)
                    return@launch
                }
                val resolvedElsewhere = io.github.audiz.resolveLocalPath(finalPath)
                if (resolvedElsewhere != finalPath && localFileExists(resolvedElsewhere)) {
                    val isHqUpgrade = qualityFolder == "HQ" && !resolvedElsewhere.replace('\\', '/').contains("/HQ/", ignoreCase = true)
                    if (!isHqUpgrade) {
                        CoreLogger.d("LocalStreamProxy", "Дубликат пропущен: $resolvedElsewhere")
                        onTrackSavedCallback?.invoke(trackId, resolvedElsewhere)
                        return@launch
                    }
                }

                val repo = repository ?: return@launch
                val totalSize = meta.totalSizeBytes
                if (totalSize <= 0L) return@launch

                CoreLogger.i("LocalStreamProxy", "Старт фоновой загрузки трека: $fullFileName")
                val chunkSize = 512 * 1024L
                var pos = 0L

                val mutableData = NSMutableData.create(length = totalSize.toULong()) ?: return@launch

                while (pos < totalSize && isActive) {
                    val end = minOf(pos + chunkSize - 1L, totalSize - 1L)
                    val enc = repo.fetchEncryptedRange(meta.directUrl, pos, end)
                    val dec = decryptAesCtrChunk(enc, meta.aesKey, pos)

                    dec.usePinned { pinned ->
                        val chunkData = NSData.create(bytes = pinned.addressOf(0), length = dec.size.toULong())
                        mutableData.appendData(chunkData)
                    }
                    pos = end + 1L
                }

                if (isActive && mutableData.length.toLong() == totalSize) {
                    val bytes = ByteArray(totalSize.toInt())
                    bytes.usePinned { pinned ->
                        mutableData.getBytes(pinned.addressOf(0), length = totalSize.toULong())
                    }
                    saveTrackFile(basePath, cleanArtist, fullFileName, bytes)
                    CoreLogger.i("LocalStreamProxy", "Трек успешно сохранен на диск в фоне: $finalPath")
                    onTrackSavedCallback?.invoke(trackId, finalPath)
                }
            } catch (_: CancellationException) {
            } catch (e: Throwable) {
                CoreLogger.e("LocalStreamProxy", "Ошибка фонового сохранения трека: ${e.message}")
            } finally {
                stateLock.lock()
                try {
                    activeDownloadJobs.remove(saveKey)
                } finally {
                    stateLock.unlock()
                }
            }
        }
        stateLock.lock()
        try {
            if (isStarted) {
                activeDownloadJobs[saveKey] = job
            } else {
                job.cancel()
            }
        } finally {
            stateLock.unlock()
        }
    }
}

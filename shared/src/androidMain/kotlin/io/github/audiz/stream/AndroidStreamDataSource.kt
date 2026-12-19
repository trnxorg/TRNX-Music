package io.github.audiz.stream

import io.github.audiz.api.refreshTrackStreamMeta
import io.github.audiz.api.readAudioRange
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import io.github.audiz.api.MusicRepository
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.api.MediaRangeException
import io.github.audiz.models.TrackStreamMeta
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

interface AndroidStreamSession : AutoCloseable {
    val totalSize: Long
    val isTorrent: Boolean get() = false
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/** A renewed URL must still refer to the same audio file on a seek or a retry. */
internal fun TrackStreamMeta.sameAudioLayout(other: TrackStreamMeta): Boolean =
    sourceId == other.sourceId && codec == other.codec && bitrate == other.bitrate &&
        totalSizeBytes == other.totalSizeBytes && encrypted == other.encrypted &&
        dzBlowfish == other.dzBlowfish && aesKey.contentEquals(other.aesKey)

/** Called under chunkFetchLock. A failed link must not be re-used on each Media3 reopen. */
internal class StreamRenewal {
    private var terminal: IOException? = null

    suspend fun read(
        current: TrackStreamMeta,
        youtube: Boolean,
        fetch: suspend (TrackStreamMeta) -> ByteArray,
        renew: suspend (TrackStreamMeta) -> TrackStreamMeta,
        onRenewed: (TrackStreamMeta) -> Unit,
        onRejectedRenewal: (TrackStreamMeta) -> Unit = {},
    ): ByteArray {
        terminal?.let { throw it }
        return try {
            fetch(current)
        } catch (e: MediaRangeException) {
            if (e.status != 401 && e.status != 403 && e.status != 410) throw e
            try {
                val fresh = renew(current)
                // A different format requires reopening the player, never splicing bytes into this file.
                if (!current.sameAudioLayout(fresh)) throw IOException("Изменился формат аудио", e)
                if (youtube && current.directUrl == fresh.directUrl) throw IOException("Повторная ссылка недоступна", e)
                try {
                    fetch(fresh).also { onRenewed(fresh) }
                } catch (rejected: MediaRangeException) {
                    if (youtube && rejected.status in listOf(401, 403, 410)) onRejectedRenewal(fresh)
                    throw rejected
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (youtube) terminal = IOException("Не удалось обновить ссылку YouTube", failure)
                throw failure
            }
        }
    }
}

/**
 * Потоковая сессия чтения аудиофайла чанками (256 КБ) с кэшированием и предзагрузкой.
 * Живёт на время воспроизведения трека и переживает повторные open/close при перемотке
 * и чтении заголовков контейнера в Media3 ExoPlayer.
 */
internal class HttpStreamSession(
    private val repository: MusicRepository,
    private val trackId: String,
    private val quality: String,
    private val onClosed: (AndroidStreamSession) -> Unit,
    private val onStreamReadFailed: () -> Unit,
    private val onStreamInitFailed: ((String?) -> Unit)? = null,
    private val onMetaLoaded: ((TrackStreamMeta) -> Unit)? = null
) : AndroidStreamSession {
    override val totalSize: Long get() = getOrFetchMeta().totalSizeBytes
    private val isClosed = AtomicBoolean(false)
    private val youtube = YtmFallback.isYoutubeAudio(trackId)
    private val renewal = StreamRenewal()
    @Volatile private var metadataError: IOException? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile private var meta: TrackStreamMeta? = null
    private val metaLock = Any()

    private val chunkSize = 256 * 1024L
    private val chunkCache = ConcurrentHashMap<Long, ByteArray>()
    private val prefetchJobs = ConcurrentHashMap<Long, Job>()
    private val chunkFetchLock = Any()

    private fun getOrFetchMeta(): TrackStreamMeta {
        meta?.let { return it }
        if (isClosed.get()) throw IOException("Stream session closed")

        synchronized(metaLock) {
            meta?.let { return it }
            if (isClosed.get()) throw IOException("Stream session closed")

            metadataError?.let { throw it }
            return try {
                runBlocking(scope.coroutineContext) {
                    val fetched = repository.getTrackStreamMeta(trackId, quality)
                    if (isClosed.get()) throw IOException("Stream session closed")
                    check(fetched.totalSizeBytes > 0) { "Неизвестен размер аудиопотока" }
                    meta = fetched
                    onMetaLoaded?.invoke(fetched)
                    fetched
                }
            } catch (e: CancellationException) {
                throw IOException("Metadata request cancelled", e)
            } catch (e: Exception) {
                AppLogger.e("AndroidStreamSession", "Ошибка получения метаданных для $trackId: ${e.message}", e)
                val error = IOException("Не удалось получить метаданные потока: ${e.message}", e)
                // ExoPlayer reopens its data source on error. Resolve at most once per failed session.
                if (youtube) metadataError = error
                if (!isClosed.get()) onStreamInitFailed?.invoke(e.message)
                throw error
            }
        }
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (isClosed.get()) return C.RESULT_END_OF_INPUT
        if (length <= 0) return 0

        val m = getOrFetchMeta()
        val totalSize = m.totalSizeBytes
        if (totalSize <= 0L || position >= totalSize) return C.RESULT_END_OF_INPUT

        val bytesToRead = minOf(length.toLong(), totalSize - position).toInt()
        if (bytesToRead <= 0) return C.RESULT_END_OF_INPUT

        val chunkIndex = position / chunkSize
        val offsetInChunk = (position % chunkSize).toInt()

        // Отменяем устаревшие prefetch-задачи при резкой перемотке далеко от текущего чанка
        cancelDistantPrefetches(chunkIndex)
        // Keep at most a small seek window, including on long FLAC albums.
        if (offsetInChunk == 0 || chunkCache.size > 12) {
            chunkCache.keys.removeIf { it !in (chunkIndex - 8)..(chunkIndex + 2) }
        }

        val chunkData = getOrFetchChunk(m, chunkIndex)
        if (chunkData == null || chunkData.size <= offsetInChunk) {
            if (!isClosed.get()) onStreamReadFailed()
            throw IOException("Не удалось прочитать чанк $chunkIndex для $trackId")
        }

        val available = chunkData.size - offsetInChunk
        val toCopy = minOf(bytesToRead, available)
        if (toCopy <= 0) return C.RESULT_END_OF_INPUT

        System.arraycopy(chunkData, offsetInChunk, buffer, offset, toCopy)

        val nextChunkIndex = chunkIndex + 1L
        val nextStart = nextChunkIndex * chunkSize
        if (nextStart < totalSize && !chunkCache.containsKey(nextChunkIndex) && !prefetchJobs.containsKey(nextChunkIndex)) {
            prefetchNextChunk(meta ?: m, nextChunkIndex)
        }

        return toCopy
    }

    private fun cancelDistantPrefetches(currentChunkIndex: Long) {
        val iterator = prefetchJobs.entries.iterator()
        while (iterator.hasNext()) {
            val (idx, job) = iterator.next()
            if (idx < currentChunkIndex || idx > currentChunkIndex + 2L) {
                job.cancel()
                iterator.remove()
            }
        }
    }

    private fun getOrFetchChunk(m: TrackStreamMeta, chunkIndex: Long): ByteArray? {
        chunkCache[chunkIndex]?.let { return it }
        if (isClosed.get()) return null

        val activeJob = prefetchJobs[chunkIndex]
        if (activeJob != null && activeJob.isActive) {
            try {
                runBlocking(Dispatchers.IO) {
                    activeJob.join()
                }
            } catch (_: Exception) {}
            chunkCache[chunkIndex]?.let { return it }
        }

        if (isClosed.get()) return null

        return synchronized(chunkFetchLock) {
            chunkCache[chunkIndex]?.let { return it }
            if (isClosed.get()) return null

            try {
                runBlocking(scope.coroutineContext) {
                    val startByte = chunkIndex * chunkSize
                    val endByte = minOf(startByte + chunkSize - 1L, m.totalSizeBytes - 1L)
                    val prepared = renewal.read(
                        meta ?: m, youtube,
                        fetch = { repository.readAudioRange(it, startByte, endByte) },
                        renew = { failed ->
                            if (isClosed.get()) throw IOException("Stream session closed")
                            repository.refreshTrackStreamMeta(trackId, quality, failed)
                        },
                        onRenewed = { meta = it },
                        onRejectedRenewal = { YtmFallback.reportRejectedYoutubeUrl(trackId, it) },
                    )
                    if (!isClosed.get()) chunkCache[chunkIndex] = prepared
                    prepared
                }
            } catch (e: Exception) {
                if (!isClosed.get()) {
                    AppLogger.e("AndroidStreamSession", "Ошибка загрузки чанка $chunkIndex: ${e.message}", e)
                }
                null
            }
        }
    }

    private fun prefetchNextChunk(m: TrackStreamMeta, chunkIndex: Long) {
        if (isClosed.get()) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val startByte = chunkIndex * chunkSize
                val endByte = minOf(startByte + chunkSize - 1L, m.totalSizeBytes - 1L)
                val prepared = repository.readAudioRange(m, startByte, endByte)
                if (isActive && !isClosed.get()) {
                    chunkCache[chunkIndex] = prepared
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                prefetchJobs.remove(chunkIndex, coroutineContext[Job]!!)
            }
        }
        if (prefetchJobs.putIfAbsent(chunkIndex, job) == null) job.start() else job.cancel()
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            scope.cancel()
            prefetchJobs.values.forEach { it.cancel() }
            prefetchJobs.clear()
            chunkCache.clear()
            onClosed(this)
        }
    }
}

/**
 * Media3 DataSource поверх [AndroidStreamSession] для потокового воспроизведения в ExoPlayer.
 */
@UnstableApi
class AndroidStreamDataSource(
    private val session: AndroidStreamSession
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var currentPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)

        val totalSize = session.totalSize
        if (dataSpec.position > totalSize) {
            throw IOException("Requested position ${dataSpec.position} exceeds stream size $totalSize")
        }

        currentPosition = dataSpec.position
        val available = totalSize - currentPosition
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, available)
        } else {
            available
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val readCount = session.readAt(currentPosition, buffer, offset, toRead)
        if (readCount == C.RESULT_END_OF_INPUT || readCount <= 0) {
            return C.RESULT_END_OF_INPUT
        }

        currentPosition += readCount
        bytesRemaining -= readCount
        bytesTransferred(readCount)
        return readCount
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    class Factory(private val session: AndroidStreamSession) : DataSource.Factory {
        override fun createDataSource(): DataSource = AndroidStreamDataSource(session)
    }
}

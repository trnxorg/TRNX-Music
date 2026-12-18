package io.github.audiz.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import io.github.audiz.api.MusicRepository
import io.github.audiz.api.decryptAesCtrChunk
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

/**
 * Потоковая сессия чтения аудиофайла чанками (256 КБ) с кэшированием и предзагрузкой.
 * Живёт на время воспроизведения трека и переживает повторные open/close при перемотке
 * и чтении заголовков контейнера в Media3 ExoPlayer.
 */
class AndroidStreamSession(
    private val repository: MusicRepository,
    private val trackId: String,
    private val quality: String,
    private val onStreamReadFailed: () -> Unit,
    private val onStreamInitFailed: ((String?) -> Unit)? = null,
    private val onMetaLoaded: ((TrackStreamMeta) -> Unit)? = null
) {
    private val isClosed = AtomicBoolean(false)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile private var meta: TrackStreamMeta? = null
    private val metaLock = Any()

    private val chunkSize = 256 * 1024L
    private val chunkCache = ConcurrentHashMap<Long, ByteArray>()
    private val prefetchJobs = ConcurrentHashMap<Long, Job>()
    private val chunkFetchLock = Any()

    fun getOrFetchMeta(): TrackStreamMeta {
        meta?.let { return it }
        if (isClosed.get()) throw IOException("Stream session closed")

        synchronized(metaLock) {
            meta?.let { return it }
            if (isClosed.get()) throw IOException("Stream session closed")

            return try {
                runBlocking(Dispatchers.IO) {
                    val fetched = repository.getTrackStreamMeta(trackId, quality)
                    meta = fetched
                    onMetaLoaded?.invoke(fetched)
                    fetched
                }
            } catch (e: CancellationException) {
                throw IOException("Metadata request cancelled", e)
            } catch (e: Exception) {
                AppLogger.e("AndroidStreamSession", "Ошибка получения метаданных для $trackId: ${e.message}", e)
                if (!isClosed.get()) onStreamInitFailed?.invoke(e.message)
                throw IOException("Не удалось получить метаданные потока: ${e.message}", e)
            }
        }
    }

    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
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
            prefetchNextChunk(m, nextChunkIndex)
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
                runBlocking(Dispatchers.IO) {
                    val startByte = chunkIndex * chunkSize
                    val endByte = minOf(startByte + chunkSize - 1L, m.totalSizeBytes - 1L)
                    val rawChunk = repository.fetchEncryptedRange(m.directUrl, startByte, endByte)
                    val prepared = decryptAesCtrChunk(rawChunk, m.aesKey, startByte)
                    chunkCache[chunkIndex] = prepared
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
        val job = scope.launch {
            try {
                val startByte = chunkIndex * chunkSize
                val endByte = minOf(startByte + chunkSize - 1L, m.totalSizeBytes - 1L)
                val rawChunk = repository.fetchEncryptedRange(m.directUrl, startByte, endByte)
                if (isActive && !isClosed.get()) {
                    val prepared = decryptAesCtrChunk(rawChunk, m.aesKey, startByte)
                    chunkCache[chunkIndex] = prepared
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                prefetchJobs.remove(chunkIndex)
            }
        }
        prefetchJobs[chunkIndex] = job
    }

    fun close() {
        if (isClosed.compareAndSet(false, true)) {
            scope.cancel()
            prefetchJobs.values.forEach { it.cancel() }
            prefetchJobs.clear()
            chunkCache.clear()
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

        val meta = session.getOrFetchMeta()
        val totalSize = meta.totalSizeBytes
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

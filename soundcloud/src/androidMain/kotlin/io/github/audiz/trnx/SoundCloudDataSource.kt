package io.github.audiz.trnx

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.HttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Normal connections use one GET. On a stalled CDN response, continue at the exact byte
 * handed to Media3. Small ranges apply to this playback only, never to the catalogue. */
internal class CloudReader(
    private val url: HttpUrl,
    private var offset: Long,
    length: Long,
    private val small: AtomicBoolean,
    private val get: (Request) -> Response = { client.newCall(it).execute() },
) : Closeable {
    private val playlist = url.encodedPath.endsWith(".m3u8")
    private var end = if (length < 0) Long.MAX_VALUE else offset + length
    private var blockEnd = end
    private var total: Long? = null
    private var response: Response? = null
    private var delivered = 0L
    val remaining get() = if (end == Long.MAX_VALUE) -1L else end - offset

    private fun connect(allowRedirect: Boolean = false) {
        response?.close()
        val ranged = !playlist && small.get()
        val limit = if (ranged) minOf(offset + 12 * 1024L, end) else end
        val req = Request.Builder().url(url)
        // Let OkHttp transparently decompress even long VOD manifests.
        if (!playlist) req.header("Accept-Encoding", "identity")
        if (ranged) req.header("Connection", "close")
        if (offset > 0L || limit != Long.MAX_VALUE) {
            val last = if (limit == Long.MAX_VALUE) "" else (limit - 1L).toString()
            req.header("Range", "bytes=$offset-$last")
        }
        val res = get(req.build())
        response = res
        if (allowRedirect && res.isRedirect) return
        val size = res.body?.contentLength() ?: -1L
        when (res.code) {
            200 -> {
                if (offset != 0L) throw IOException("SoundCloud не поддерживает продолжение потока")
                if (size >= 0L) {
                    total = size
                    end = minOf(end, size)
                }
                blockEnd = end
            }
            206 -> {
                val match = contentRange.matchEntire(res.header("Content-Range").orEmpty())
                    ?: throw IOException("SoundCloud не подтвердил диапазон")
                val (first, last, bytes) = match.groupValues.drop(1).map { it.toLongOrNull() ?: -1L }
                if (first != offset || last !in first until minOf(limit, bytes) ||
                    total?.let { it != bytes } == true || size >= 0 && size != last + 1 - first) {
                    throw IOException("Неверный диапазон SoundCloud")
                }
                total = bytes
                end = minOf(end, bytes)
                blockEnd = last + 1
            }
            else -> throw IOException("SoundCloud · HTTP ${res.code}")
        }
    }

    fun open(allowRedirect: Boolean = false): Response {
        connect(allowRedirect)
        return checkNotNull(response)
    }

    fun read(buffer: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        while (offset < end) {
            if (Thread.currentThread().isInterrupted) throw IOException("Чтение прервано")
            if (offset == blockEnd) connect()
            val count = minOf(length.toLong(), blockEnd - offset).toInt()
            val n = try {
                checkNotNull(response?.body).byteStream().read(buffer, start, count)
            } catch (e: SocketTimeoutException) {
                if (playlist || delivered == 0L || total == null || !small.compareAndSet(false, true)) throw e
                connect()
                continue
            }
            if (n < 0 && end != Long.MAX_VALUE) throw EOFException("Неполный ответ SoundCloud")
            if (n > 0) {
                offset += n
                delivered += n
            }
            return n
        }
        return -1
    }

    override fun close() { response?.close() }

    companion object {
        private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""")
        private val routed = io.github.audiz.network.RoutedOkHttp {
            connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS).followRedirects(false)
            .protocols(listOf(Protocol.HTTP_1_1))
        }
        private val client get() = routed.client()
    }
}

@UnstableApi
class SoundCloudDataSource private constructor(private val small: AtomicBoolean) : BaseDataSource(true) {
    private var reader: CloudReader? = null
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val url = SoundCloudProtocol.mediaUrl(dataSpec.uri.toString())
            ?: throw IOException("Недоступный адрес SoundCloud")
        val source = CloudReader(url, dataSpec.position, dataSpec.length, small)
        reader = source
        source.open()
        uri = dataSpec.uri
        transferStarted(dataSpec)
        return source.remaining
    }

    override fun getUri() = uri

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(reader).read(buffer, offset, length).also { if (it > 0) bytesTransferred(it) }

    override fun close() {
        reader?.close()
        reader = null
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }

    class Factory : DataSource.Factory {
        private val small = AtomicBoolean()
        override fun createDataSource(): DataSource = SoundCloudDataSource(small)
    }
}

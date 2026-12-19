package io.github.audiz.trnx

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class CloudReaderTest {
    private val url = "https://playback.media-streaming.soundcloud.cloud/test.m4s".toHttpUrl()
    private val payload = ByteArray(59_213) { (it % 213).toByte() }
    private fun response(request: Request, code: Int, body: ResponseBody, range: String? = null) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(body).apply { if (range != null) header("Content-Range", "bytes $range/${payload.size}") }.build()

    @Test fun continueStalledReadWithoutDuplicatingOrLosingBytes() {
        val small = AtomicBoolean()
        val calls = mutableListOf<String?>()
        val received = Buffer()
        CloudReader(url, 0, -1, small) { request ->
            val range = request.header("Range")
            calls.add(range)
            if (range == null) {
                val timeout = object : ForwardingSource(Buffer().write(payload, 0, 15951)) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val n = super.read(sink, byteCount)
                        if (n == -1L) throw SocketTimeoutException()
                        return n
                    }
                }.buffer()
                response(request, 200, object : ResponseBody() {
                    override fun contentType() = null
                    override fun contentLength() = payload.size.toLong()
                    override fun source() = timeout
                })
            } else {
                val bounds = range.substringAfter('=')
                val (first, last) = bounds.split('-').map(String::toInt)
                response(request, 206, payload.copyOfRange(first, last + 1).toResponseBody(), bounds)
            }
        }.use { reader ->
            reader.open()
            val block = ByteArray(509)
            while (true) {
                val n = reader.read(block, 0, block.size)
                if (n < 0) break
                received.write(block, 0, n)
            }
            assertEquals(0L, reader.remaining)
        }
        assertContentEquals(payload, received.readByteArray())
        assertNull(calls.first())
        assertEquals("bytes=15951-28238", calls[1])
        assertEquals(5, calls.size)
        assertTrue(small.get())
    }

    @Test fun rejectIgnoredOrShiftedRanges() {
        for (code in listOf(200, 206)) {
            CloudReader(url, 42, 4, AtomicBoolean()) { request ->
                response(request, code, payload.take(4).toByteArray().toResponseBody(), "0-3")
            }.use { assertFailsWith<IOException> { it.open() } }
        }
    }

    @Test fun manifestAllowsTransparentCompressionAndNormalMediaUsesOneRequest() {
        val data = "https://playback.media-streaming.soundcloud.cloud/index.m3u8".toHttpUrl()
        CloudReader(data, 0, -1, AtomicBoolean(true)) { req ->
            assertNull(req.header("Range"))
            assertNull(req.header("Accept-Encoding"))
            response(req, 200, "#EXTM3U".toResponseBody())
        }.use { it.open() }
        var count = 0
        CloudReader(url, 0, -1, AtomicBoolean()) { req ->
            count++
            response(req, 200, payload.toResponseBody())
        }.use {
            it.open()
            val bytes = ByteArray(payload.size)
            var cursor = 0
            while (cursor < bytes.size) {
                val n = it.read(bytes, cursor, bytes.size - cursor)
                assertTrue(n > 0)
                cursor += n
            }
            assertContentEquals(payload, bytes)
            assertEquals(-1, it.read(bytes, 0, bytes.size))
        }
        assertEquals(1, count)
    }
}

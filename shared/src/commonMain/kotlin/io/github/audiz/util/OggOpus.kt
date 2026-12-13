package io.github.audiz.util

import kotlin.random.Random

/** RFC 7845. Only the container and comment header change, never the Opus packets. */
internal class OggOpus(inputSize: Int, head: ByteArray, tags: ByteArray) {
    private val serial = Random.nextInt()
    private val output = AudioMetadataTagger.ByteArrayBuilder(inputSize + tags.size + 4096)
    private val header = ByteArray(27 + 255)
    private val payload = ByteArray(255 * 255)
    private var sequence = 0
    private var segments = 0
    private var used = 0
    private var granule = 0L
    private var pageStart = 0L

    init {
        "OggS".encodeToByteArray().copyInto(header)
        header.putLE(14, serial.toLong(), 4)
        headerPacket(head, 2)
        headerPacket(tags, 0)
    }

    private fun flush(flags: Int, position: Long) {
        header[5] = flags.toByte()
        header.putLE(6, position, 8)
        header.putLE(18, sequence++.toLong(), 4)
        header.putLE(22, 0, 4)
        header[26] = segments.toByte()
        val crc = checksum(payload, used, checksum(header, 27 + segments, 0))
        header.putLE(22, crc.toLong(), 4)
        output.write(header, 0, 27 + segments)
        output.write(payload, 0, used)
        used = 0
        segments = 0
        pageStart = granule
    }

    private fun headerPacket(bytes: ByteArray, flags: Int) {
        var offset = 0
        var type = flags
        // A multiple of 255 still needs the terminating zero-length segment.
        while (true) {
            val n = minOf(255, bytes.size - offset)
            header[27 + segments++] = n.toByte()
            bytes.copyInto(payload, used, offset, offset + n)
            used += n
            offset += n
            if (n < 255) {
                flush(type, 0L)
                return
            }
            if (segments == 255) {
                flush(type, -1L)
                type = 1
            }
        }
    }

    fun audio(data: ByteArray, start: Int, length: Int) {
        val count = length / 255 + 1
        require(count <= 255)
        if (segments + count > 255 || granule - pageStart >= 48_000) flush(0, granule)
        repeat(count - 1) { header[27 + segments++] = 255.toByte() }
        header[27 + segments++] = (length % 255).toByte()
        data.copyInto(payload, used, start, start + length)
        used += length
        granule += packetSamples(data, start, length)
    }

    fun finish(discard: Int): ByteArray {
        require(segments > 0 && discard in 0..(granule - pageStart))
        flush(4, granule - discard)
        return output.toByteArray()
    }

    companion object {
        // For downloaded Ogg Opus, replace the two header packets and keep audio pages intact.
        internal fun retag(data: ByteArray, tags: ByteArray): ByteArray {
            var pos = 0
            fun pageEnd(): Int {
                require(data.decodeToString(pos, pos + 4) == "OggS" && data[pos + 4].toInt() == 0)
                val n = data[pos + 26].toInt() and 255
                var end = pos + 27 + n
                repeat(n) { end += data[pos + 27 + it].toInt() and 255 }
                require(n > 0 && end <= data.size)
                return end
            }
            val first = pageEnd()
            val head = data.copyOfRange(27 + (data[26].toInt() and 255), first)
            require(head.size in 19..512 && head.decodeToString(0, 8) == "OpusHead")
            val writer = OggOpus(data.size, head, tags)
            pos = first
            val comments = pos + 27 + (data[pos + 26].toInt() and 255)
            require(data.decodeToString(comments, comments + 8) == "OpusTags")
            do {
                val end = pageEnd()
                val continued = data[pos + 26 + (data[pos + 26].toInt() and 255)].toInt() == -1
                pos = end
            } while (continued)
            require(pos < data.size)
            while (pos < data.size) {
                val end = pageEnd()
                require((14..17).all { data[pos + it] == data[it] })
                val page = data.copyOfRange(pos, end)
                page.putLE(14, writer.serial.toLong(), 4)
                page.putLE(18, writer.sequence++.toLong(), 4)
                page.putLE(22, 0, 4)
                page.putLE(22, checksum(page, page.size, 0).toLong(), 4)
                writer.output.write(page)
                pos = end
            }
            return writer.output.toByteArray()
        }

        // RFC 6716 section 3.1, durations in samples at the Ogg Opus clock of 48 kHz.
        internal fun packetSamples(data: ByteArray, start: Int, length: Int): Int {
            val toc = data[start].toInt() and 255
            val config = toc ushr 3
            val frame = when {
                config >= 16 -> 120 shl (config and 3)
                config >= 12 -> 480 shl (config and 1)
                config and 3 == 3 -> 2880
                else -> 480 shl (config and 3)
            }
            val frames = when (toc and 3) {
                0 -> 1
                3 -> {
                    require(length >= 2)
                    data[start + 1].toInt() and 63
                }
                else -> 2
            }
            return (frame * frames).also { require(it in 120..5760) }
        }

        private val table = IntArray(256) { index ->
            var crc = index shl 24
            repeat(8) { crc = (crc shl 1) xor (if (crc < 0) 0x04c11db7 else 0) }
            crc
        }

        private fun checksum(data: ByteArray, size: Int, seed: Int): Int {
            var crc = seed
            for (i in 0 until size) {
                crc = (crc shl 8) xor table[(crc ushr 24) xor (data[i].toInt() and 255)]
            }
            return crc
        }

        private fun ByteArray.putLE(start: Int, value: Long, length: Int) {
            for (i in 0 until length) this[start + i] = (value ushr (8 * i)).toByte()
        }
    }
}

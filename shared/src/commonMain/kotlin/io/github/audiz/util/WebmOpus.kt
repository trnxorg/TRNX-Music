package io.github.audiz.util

/** Reader for single-track WebM audio. Unexpected layouts are kept in the original container. */
internal class WebmOpus(private val input: AudioInput) {
    private val pos get() = input.position
    private var track = -1L
    private var padding = 0
    private var hasPackets = false

    private suspend fun byte() = input.byte()

    private suspend fun vint(id: Boolean = false): Long {
        val first = byte()
        val width = first.countLeadingZeroBits() - 23
        require(width in 1..(if (id) 4 else 8))
        var value = (if (id) first else first and (255 ushr width)).toLong()
        repeat(width - 1) { value = (value shl 8) or byte().toLong() }
        return if (!id && value == (1L shl (7 * width)) - 1) -1 else value
    }

    private suspend fun number(end: Long): Long {
        require(end - pos in 1L..8L)
        var value = 0L
        while (pos < end) value = (value shl 8) or byte().toLong()
        return value
    }

    private suspend inline fun children(end: Long, read: (Int, Long) -> Unit) {
        while (pos < end) {
            val id = vint(id = true).toInt()
            val length = vint()
            val next = if (length == -1L && id == 0x18538067) end else {
                require(length in 0L..(end - pos))
                pos + length
            }
            read(id, next)
            require(pos <= next)
            input.skip(next - pos)
        }
    }

    private suspend fun trackEntry(end: Long): ByteArray {
        require(track == -1L)
        var opus = false
        var header: ByteArray? = null
        var delay: Int? = null
        children(end) { id, next ->
            when (id) {
                0xD7 -> track = number(next)
                0x86 -> opus = next - pos == 6L && input.bytes(6).decodeToString() == "A_OPUS"
                0x63A2 -> {
                    require(next - pos in 19L..512L)
                    header = input.bytes((next - pos).toInt())
                }
                0x56AA -> delay = samples(number(next))
                0x6D80 -> error("Unsupported track encoding")
            }
        }
        val head = requireNotNull(header)
        require(opus && track > 0 && head.decodeToString(0, 8) == "OpusHead")
        delay?.let {
            require(it <= 65535)
            head[10] = it.toByte()
            head[11] = (it ushr 8).toByte()
        }
        return head
    }

    private fun samples(ns: Long): Int {
        require(ns in 0L..1_000_000_000L)
        return ((ns * 48_000 + 500_000_000) / 1_000_000_000).toInt()
    }

    private suspend fun block(end: Long, writer: OggOpus) {
        require(padding == 0 && vint() == track)
        input.skip(2) // relative timecode
        val flags = byte()
        require(flags and 6 == 0 && pos < end) // YouTube audio uses one Opus packet per block.
        require(end - pos < 65025)
        input.opusPacket((end - pos).toInt(), writer)
        hasPackets = true
    }

    private suspend fun cluster(end: Long, writer: OggOpus) {
        children(end) { id, next ->
            when (id) {
                0xA3 -> block(next, writer)
                0xA0 -> {
                    var discard = 0
                    children(next) { tag, limit ->
                        when (tag) {
                            0xA1 -> block(limit, writer)
                            0x75A2 -> discard = samples(number(limit))
                        }
                    }
                    padding = discard
                }
            }
        }
    }

    suspend fun remux(tags: ByteArray, write: AudioOutput) {
        var output: OggOpus? = null
        children(input.size) { id, end ->
            if (id == 0x18538067) children(end) { element, limit ->
                when (element) {
                    0x1654AE6B -> children(limit) { tag, next ->
                        if (tag == 0xAE) output = OggOpus(trackEntry(next), tags, write)
                    }
                    0x1F43B675 -> cluster(limit, requireNotNull(output))
                }
            }
        }
        require(hasPackets)
        return requireNotNull(output).finish(padding)
    }
}

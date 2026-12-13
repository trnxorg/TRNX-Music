package io.github.audiz.util

/** Reader for single-track WebM audio. Unexpected layouts are kept in the original container. */
internal class WebmOpus(private val data: ByteArray) {
    private var pos = 0
    private var track = -1L
    private var padding = 0
    private var packets = 0

    private fun byte(): Int = data[pos++].toInt() and 255

    private fun vint(id: Boolean = false): Long {
        val first = byte()
        val width = first.countLeadingZeroBits() - 23
        require(width in 1..(if (id) 4 else 8))
        var value = (if (id) first else first and (255 ushr width)).toLong()
        repeat(width - 1) { value = (value shl 8) or byte().toLong() }
        return if (!id && value == (1L shl (7 * width)) - 1) -1 else value
    }

    private fun number(end: Int): Long {
        require(end - pos in 1..8)
        var value = 0L
        while (pos < end) value = (value shl 8) or byte().toLong()
        return value
    }

    private inline fun children(end: Int, read: (Int, Int) -> Unit) {
        while (pos < end) {
            val id = vint(id = true).toInt()
            val length = vint()
            val next = if (length == -1L && id == 0x18538067) end else {
                require(length in 0L..(end - pos).toLong())
                pos + length.toInt()
            }
            read(id, next)
            require(pos <= next)
            pos = next
        }
    }

    private fun trackEntry(end: Int): ByteArray {
        require(track == -1L)
        var opus = false
        var header: ByteArray? = null
        var delay: Int? = null
        children(end) { id, next ->
            when (id) {
                0xD7 -> track = number(next)
                0x86 -> opus = next - pos == 6 && data.decodeToString(pos, next) == "A_OPUS"
                0x63A2 -> {
                    require(next - pos in 19..512)
                    header = data.copyOfRange(pos, next)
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

    private fun block(end: Int, writer: OggOpus) {
        require(padding == 0 && vint() == track)
        pos += 2 // relative timecode
        val flags = byte()
        require(flags and 6 == 0 && pos < end) // YouTube audio uses one Opus packet per block.
        require(++packets <= 1_000_000)
        writer.audio(data, pos, end - pos)
    }

    private fun cluster(end: Int, writer: OggOpus) {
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

    fun remux(tags: ByteArray): ByteArray {
        var output: OggOpus? = null
        children(data.size) { id, end ->
            if (id == 0x18538067) children(end) { element, limit ->
                when (element) {
                    0x1654AE6B -> children(limit) { tag, next ->
                        if (tag == 0xAE) output = OggOpus(data.size, trackEntry(next), tags)
                    }
                    0x1F43B675 -> cluster(limit, requireNotNull(output))
                }
            }
        }
        require(packets > 0)
        return requireNotNull(output).finish(padding)
    }
}

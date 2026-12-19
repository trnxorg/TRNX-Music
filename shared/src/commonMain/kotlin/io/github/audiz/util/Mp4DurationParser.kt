package io.github.audiz.util

interface Mp4ByteSource {
    val length: Long
    fun readAt(offset: Long, buffer: ByteArray, count: Int): Int
}

/**
 * Парсер длительности MP4/M4A/fMP4 по боксам контейнера.
 * Используется на всех платформах (включая iOS, где AVFoundation суммирует mvhd+mehd
 * на фрагментированных YouTube DASH M4A и возвращает 2x длительность).
 */
object Mp4DurationParser {

    private data class Mp4HeaderBox(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Long,
    )

    private data class MoovTimingInfo(
        val mvhdTimescale: Long = 0L,
        val mvhdDuration: Long = 0L,
        val mdhdTimescale: Long = 0L,
        val mdhdDuration: Long = 0L,
        val mehdDuration: Long = 0L,
        val trexDefaultSampleDuration: Long = 0L,
    )

    private data class MoofFragmentInfo(
        val tfdt: Long? = null,
        val duration: Long = 0L,
    )

    fun isMp4Container(source: Mp4ByteSource): Boolean {
        if (source.length < 12L) return false
        val header = ByteArray(12)
        val read = source.readAt(0L, header, 12)
        return read >= 8 &&
            header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
    }

    fun extractDurationMs(source: Mp4ByteSource): Long {
        val fileLen = source.length
        if (fileLen < 16L) return 0L
        val scratch = ByteArray(16)
        var pos = 0L
        var moovInfo = MoovTimingInfo()
        var sawMoov = false
        var firstTfdt: Long? = null
        var lastTfdt: Long? = null
        var lastFragmentDur = 0L
        var sumFragmentDurs = 0L
        var sawMoof = false
        var continuousTimestamps = true

        while (pos + 8L <= fileLen) {
            val box = readBoxHeader(source, pos, fileLen, scratch) ?: break
            val contentStart = box.offset + box.headerSize
            val contentEnd = box.offset + box.size
            when (box.type) {
                "moov" -> {
                    sawMoov = true
                    moovInfo = parseMoovTimingInfo(source, contentStart, contentEnd, scratch)
                    if (moovInfo.mvhdTimescale > 0L && moovInfo.mvhdDuration > 0L) {
                        return ticksToMs(moovInfo.mvhdDuration, moovInfo.mvhdTimescale)
                    }
                    if (moovInfo.mdhdTimescale > 0L && moovInfo.mdhdDuration > 0L) {
                        return ticksToMs(moovInfo.mdhdDuration, moovInfo.mdhdTimescale)
                    }
                    if (moovInfo.mvhdTimescale > 0L && moovInfo.mehdDuration > 0L) {
                        return ticksToMs(moovInfo.mehdDuration, moovInfo.mvhdTimescale)
                    }
                }
                "moof" -> {
                    sawMoof = true
                    val frag = parseMoofFragment(
                        source = source,
                        moofStart = contentStart,
                        moofEnd = contentEnd,
                        fallbackDefaultSampleDuration = moovInfo.trexDefaultSampleDuration,
                        scratch = scratch,
                    )
                    // Separate DASH segments can restart tfdt or omit it altogether.
                    if (frag.tfdt == null || (lastTfdt != null && frag.tfdt <= lastTfdt)) {
                        continuousTimestamps = false
                    } else {
                        if (firstTfdt == null) firstTfdt = frag.tfdt
                        lastTfdt = frag.tfdt
                    }
                    lastFragmentDur = frag.duration
                    sumFragmentDurs += frag.duration
                }
            }
            pos += box.size
        }

        if (sawMoov && sawMoof) {
            val timescale = when {
                moovInfo.mdhdTimescale > 0L -> moovInfo.mdhdTimescale
                moovInfo.mvhdTimescale > 0L -> moovInfo.mvhdTimescale
                else -> 44100L
            }
            val totalTicks = if (continuousTimestamps && lastTfdt != null) {
                (lastTfdt - (firstTfdt ?: 0L)) + lastFragmentDur
            } else {
                sumFragmentDurs
            }
            if (totalTicks > 0L) {
                return ticksToMs(totalTicks, timescale)
            }
        }
        return 0L
    }

    private fun ticksToMs(ticks: Long, timescale: Long): Long {
        if (ticks <= 0L || timescale <= 0L) return 0L
        return if (ticks <= Long.MAX_VALUE / 1000L) {
            (ticks * 1000L) / timescale
        } else {
            ((ticks.toDouble() / timescale.toDouble()) * 1000.0).toLong()
        }
    }

    private fun readBoxHeader(
        source: Mp4ByteSource,
        pos: Long,
        limit: Long,
        scratch: ByteArray,
    ): Mp4HeaderBox? {
        if (pos + 8L > limit) return null
        if (!readExact(source, pos, scratch, 8)) return null
        val sizeRaw = readUInt32(scratch, 0)
        val typeStr = ascii4(scratch, 4)
        val (boxSize, headerSize) = when (sizeRaw) {
            1L -> {
                if (pos + 16L > limit) return null
                if (!readExact(source, pos + 8L, scratch, 8)) return null
                readInt64(scratch, 0) to 16L
            }
            0L -> (limit - pos) to 8L
            else -> sizeRaw to 8L
        }
        if (boxSize < headerSize || pos + boxSize > limit) return null
        return Mp4HeaderBox(type = typeStr, offset = pos, size = boxSize, headerSize = headerSize)
    }

    private fun parseMoovTimingInfo(
        source: Mp4ByteSource,
        moovStart: Long,
        moovEnd: Long,
        scratch: ByteArray,
    ): MoovTimingInfo {
        var info = MoovTimingInfo()
        var pos = moovStart
        while (pos + 8L <= moovEnd) {
            val child = readBoxHeader(source, pos, moovEnd, scratch) ?: break
            val contentStart = child.offset + child.headerSize
            val contentEnd = child.offset + child.size
            when (child.type) {
                "mvhd" -> {
                    if (contentStart + 20L <= contentEnd && readExact(source, contentStart, scratch, 1)) {
                        val version = scratch[0].toInt() and 0xFF
                        if (version == 1 && contentStart + 32L <= contentEnd && readExact(source, contentStart + 20L, scratch, 12)) {
                            val ts = readUInt32(scratch, 0)
                            val dur = readInt64(scratch, 4)
                            info = info.copy(mvhdTimescale = ts, mvhdDuration = dur)
                        } else if (version == 0 && readExact(source, contentStart + 12L, scratch, 8)) {
                            val ts = readUInt32(scratch, 0)
                            val dur = readUInt32(scratch, 4)
                            info = info.copy(mvhdTimescale = ts, mvhdDuration = dur)
                        }
                    }
                }
                "trak" -> {
                    val sub = parseTrakMdhd(source, contentStart, contentEnd, scratch)
                    if (sub.first > 0L) {
                        info = info.copy(mdhdTimescale = sub.first, mdhdDuration = sub.second)
                    }
                }
                "mvex" -> {
                    var mvPos = contentStart
                    while (mvPos + 8L <= contentEnd) {
                        val mvChild = readBoxHeader(source, mvPos, contentEnd, scratch) ?: break
                        val mvContent = mvChild.offset + mvChild.headerSize
                        val mvEnd = mvChild.offset + mvChild.size
                        if (mvChild.type == "mehd" && mvContent + 8L <= mvEnd && readExact(source, mvContent, scratch, 1)) {
                            val ver = scratch[0].toInt() and 0xFF
                            val dur = if (ver == 1 && mvContent + 12L <= mvEnd && readExact(source, mvContent + 4L, scratch, 8)) {
                                readInt64(scratch, 0)
                            } else if (readExact(source, mvContent + 4L, scratch, 4)) {
                                readUInt32(scratch, 0)
                            } else {
                                0L
                            }
                            if (dur > 0L) info = info.copy(mehdDuration = dur)
                        } else if (mvChild.type == "trex" && mvContent + 20L <= mvEnd && readExact(source, mvContent + 12L, scratch, 4)) {
                            val defaultDur = readUInt32(scratch, 0)
                            if (defaultDur > 0L) info = info.copy(trexDefaultSampleDuration = defaultDur)
                        }
                        mvPos += mvChild.size
                    }
                }
            }
            pos += child.size
        }
        return info
    }

    private fun parseTrakMdhd(
        source: Mp4ByteSource,
        start: Long,
        end: Long,
        scratch: ByteArray,
    ): Pair<Long, Long> {
        var pos = start
        while (pos + 8L <= end) {
            val box = readBoxHeader(source, pos, end, scratch) ?: break
            val contentStart = box.offset + box.headerSize
            val contentEnd = box.offset + box.size
            if (box.type == "mdia") {
                var mdPos = contentStart
                while (mdPos + 8L <= contentEnd) {
                    val mdChild = readBoxHeader(source, mdPos, contentEnd, scratch) ?: break
                    val cs = mdChild.offset + mdChild.headerSize
                    val ce = mdChild.offset + mdChild.size
                    if (mdChild.type == "mdhd" && cs + 20L <= ce && readExact(source, cs, scratch, 1)) {
                        val version = scratch[0].toInt() and 0xFF
                        return if (version == 1 && cs + 32L <= ce && readExact(source, cs + 20L, scratch, 12)) {
                            readUInt32(scratch, 0) to readInt64(scratch, 4)
                        } else if (readExact(source, cs + 12L, scratch, 8)) {
                            readUInt32(scratch, 0) to readUInt32(scratch, 4)
                        } else {
                            0L to 0L
                        }
                    }
                    mdPos += mdChild.size
                }
            }
            pos += box.size
        }
        return 0L to 0L
    }

    private fun parseMoofFragment(
        source: Mp4ByteSource,
        moofStart: Long,
        moofEnd: Long,
        fallbackDefaultSampleDuration: Long,
        scratch: ByteArray,
    ): MoofFragmentInfo {
        var tfdt: Long? = null
        var fragmentDuration = 0L
        var pos = moofStart
        while (pos + 8L <= moofEnd) {
            val child = readBoxHeader(source, pos, moofEnd, scratch) ?: break
            if (child.type == "traf") {
                var defaultSampleDuration = fallbackDefaultSampleDuration
                var trunPos = child.offset + child.headerSize
                val trafEnd = child.offset + child.size
                while (trunPos + 8L <= trafEnd) {
                    val tChild = readBoxHeader(source, trunPos, trafEnd, scratch) ?: break
                    val cs = tChild.offset + tChild.headerSize
                    val ce = tChild.offset + tChild.size
                    when (tChild.type) {
                        "tfhd" -> {
                            if (cs + 8L <= ce && readExact(source, cs + 1L, scratch, 3)) {
                                val flags = readUInt24(scratch, 0)
                                var fieldPos = cs + 8L
                                if ((flags and 0x01) != 0) fieldPos += 8L
                                if ((flags and 0x02) != 0) fieldPos += 4L
                                if ((flags and 0x08) != 0 && fieldPos + 4L <= ce && readExact(source, fieldPos, scratch, 4)) {
                                    defaultSampleDuration = readUInt32(scratch, 0)
                                }
                            }
                        }
                        "tfdt" -> {
                            if (cs + 8L <= ce && readExact(source, cs, scratch, 1)) {
                                val version = scratch[0].toInt() and 0xFF
                                tfdt = if (version == 1 && cs + 12L <= ce && readExact(source, cs + 4L, scratch, 8)) {
                                    readInt64(scratch, 0)
                                } else if (readExact(source, cs + 4L, scratch, 4)) {
                                    readUInt32(scratch, 0)
                                } else {
                                    tfdt
                                }
                            }
                        }
                        "trun" -> {
                            if (cs + 8L <= ce && readExact(source, cs + 1L, scratch, 7)) {
                                val flags = readUInt24(scratch, 0)
                                val sampleCount = readUInt32(scratch, 3)
                                var entryPos = cs + 8L
                                if ((flags and 0x01) != 0) entryPos += 4L
                                if ((flags and 0x04) != 0) entryPos += 4L
                                val hasDuration = (flags and 0x100) != 0
                                if (!hasDuration) {
                                    val perSample = if (defaultSampleDuration > 0L) defaultSampleDuration else 1024L
                                    fragmentDuration += sampleCount * perSample
                                } else {
                                    val entryStride = 4L +
                                        (if ((flags and 0x200) != 0) 4L else 0L) +
                                        (if ((flags and 0x400) != 0) 4L else 0L) +
                                        (if ((flags and 0x800) != 0) 4L else 0L)
                                    var i = 0L
                                    while (i < sampleCount && entryPos + 4L <= ce && readExact(source, entryPos, scratch, 4)) {
                                        fragmentDuration += readUInt32(scratch, 0)
                                        entryPos += entryStride
                                        i++
                                    }
                                }
                            }
                        }
                    }
                    trunPos += tChild.size
                }
            }
            pos += child.size
        }
        return MoofFragmentInfo(tfdt = tfdt, duration = fragmentDuration)
    }

    private fun readExact(source: Mp4ByteSource, offset: Long, buffer: ByteArray, count: Int): Boolean {
        if (offset < 0L || count <= 0 || offset + count > source.length) return false
        return source.readAt(offset, buffer, count) == count
    }

    private fun readUInt24(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 16) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            (buf[offset + 2].toInt() and 0xFF)

    private fun readUInt32(buf: ByteArray, offset: Int): Long =
        ((buf[offset].toLong() and 0xFFL) shl 24) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 8) or
            (buf[offset + 3].toLong() and 0xFFL)

    private fun readInt64(buf: ByteArray, offset: Int): Long =
        (readUInt32(buf, offset) shl 32) or readUInt32(buf, offset + 4)

    private fun ascii4(buf: ByteArray, offset: Int): String {
        val chars = CharArray(4)
        for (i in 0 until 4) {
            chars[i] = (buf[offset + i].toInt() and 0xFF).toChar()
        }
        return chars.concatToString()
    }
}

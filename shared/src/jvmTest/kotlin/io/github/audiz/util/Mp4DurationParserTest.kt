package io.github.audiz.util

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Mp4DurationParserTest {

    private class ByteArrayMp4Source(private val bytes: ByteArray) : Mp4ByteSource {
        override val length: Long = bytes.size.toLong()
        override fun readAt(offset: Long, buffer: ByteArray, count: Int): Int {
            val start = offset.toInt()
            if (start < 0 || start >= bytes.size || count <= 0) return 0
            val toCopy = minOf(count, bytes.size - start)
            bytes.copyInto(buffer, 0, start, start + toCopy)
            return toCopy
        }
    }

    @Test
    fun `fragmented YouTube DASH M4A with both mvhd and mehd returns 1x duration, not 2x`() {
        val mvhd = buildMvhdV0(timescale = 1000L, duration = 200_000L)
        val mehd = buildMehdV0(duration = 200_000L)
        val mvex = wrapBox("mvex", mehd)
        val moov = wrapBox("moov", mvhd + mvex)
        val moof = buildMoof(tfdt = 0L, sampleCount = 8613L, defaultSampleDuration = 1024L)
        val fileBytes = buildFtyp() + moov + moof

        val source = ByteArrayMp4Source(fileBytes)
        assertTrue(Mp4DurationParser.isMp4Container(source))
        assertEquals(200_000L, Mp4DurationParser.extractDurationMs(source))
    }

    @Test
    fun `falls back to mehd when mvhd and mdhd durations are zero`() {
        val mvhd = buildMvhdV0(timescale = 1000L, duration = 0L)
        val mdhd = buildMdhdV0(timescale = 44100L, duration = 0L)
        val trak = wrapBox("trak", wrapBox("mdia", mdhd))
        val mvex = wrapBox("mvex", buildMehdV0(duration = 185_500L))
        val moov = wrapBox("moov", mvhd + trak + mvex)

        assertEquals(185_500L, Mp4DurationParser.extractDurationMs(ByteArrayMp4Source(buildFtyp() + moov)))
    }

    @Test
    fun `falls back to mdhd when mvhd duration is zero`() {
        val mvhd = buildMvhdV0(timescale = 1000L, duration = 0L)
        val mdhd = buildMdhdV0(timescale = 44100L, duration = 44100L * 210L)
        val trak = wrapBox("trak", wrapBox("mdia", mdhd))
        val moov = wrapBox("moov", mvhd + trak)

        assertEquals(210_000L, Mp4DurationParser.extractDurationMs(ByteArrayMp4Source(buildFtyp() + moov)))
    }

    @Test
    fun `computes duration from moof fragments when moov has no duration`() {
        val mvhd = buildMvhdV0(timescale = 1000L, duration = 0L)
        val mdhd = buildMdhdV0(timescale = 48000L, duration = 0L)
        val trak = wrapBox("trak", wrapBox("mdia", mdhd))
        val moov = wrapBox("moov", mvhd + trak)
        val moof1 = buildMoof(tfdt = 0L, sampleCount = 100L, defaultSampleDuration = 1024L)
        val moof2 = buildMoof(tfdt = 102_400L, sampleCount = 100L, defaultSampleDuration = 1024L)

        val expectedMs = (204_800L * 1000L) / 48000L
        assertEquals(expectedMs, Mp4DurationParser.extractDurationMs(ByteArrayMp4Source(buildFtyp() + moov + moof1 + moof2)))
    }

    @Test
    fun `isMp4Container returns false for non-MP4 data`() {
        val mp3Header = "ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000".encodeToByteArray()
        assertFalse(Mp4DurationParser.isMp4Container(ByteArrayMp4Source(mp3Header)))
    }

    private fun buildFtyp(): ByteArray = wrapBox("ftyp", "M4A \u0000\u0000\u0000\u0000".encodeToByteArray())

    private fun buildMvhdV0(timescale: Long, duration: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(4)) // version=0, flags=0
        out.write(ByteArray(8)) // creation + modification
        out.writeInt32(timescale)
        out.writeInt32(duration)
        return wrapBox("mvhd", out.toByteArray())
    }

    private fun buildMdhdV0(timescale: Long, duration: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(4)) // version=0, flags=0
        out.write(ByteArray(8)) // creation + modification
        out.writeInt32(timescale)
        out.writeInt32(duration)
        return wrapBox("mdhd", out.toByteArray())
    }

    private fun buildMehdV0(duration: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteArray(4)) // version=0, flags=0
        out.writeInt32(duration)
        return wrapBox("mehd", out.toByteArray())
    }

    private fun buildMoof(tfdt: Long, sampleCount: Long, defaultSampleDuration: Long): ByteArray {
        val tfhdPayload = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0x08)) // version=0, flags=0x08 (default-sample-duration-present)
            writeInt32(1L) // track_ID
            writeInt32(defaultSampleDuration)
        }.toByteArray()

        val tfdtPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // version=0, flags=0
            writeInt32(tfdt)
        }.toByteArray()

        val trunPayload = ByteArrayOutputStream().apply {
            write(ByteArray(4)) // version=0, flags=0 (no per-sample duration)
            writeInt32(sampleCount)
        }.toByteArray()

        val traf = wrapBox(
            "traf",
            wrapBox("tfhd", tfhdPayload) + wrapBox("tfdt", tfdtPayload) + wrapBox("trun", trunPayload),
        )
        return wrapBox("moof", traf)
    }

    private fun wrapBox(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        out.writeInt32((8 + payload.size).toLong())
        out.write(type.encodeToByteArray())
        out.write(payload)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeInt32(value: Long) {
        write(((value ushr 24) and 0xFF).toInt())
        write(((value ushr 16) and 0xFF).toInt())
        write(((value ushr 8) and 0xFF).toInt())
        write((value and 0xFF).toInt())
    }
}

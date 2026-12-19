package io.github.audiz.util

import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

class FragmentedAudioDurationTest {
    private fun ints(vararg fields: Int) = ByteBuffer.allocate(4 * fields.size).apply {
        fields.forEach { putInt(it) }
    }.array()

    private fun box(type: String, data: ByteArray) = ints(data.size + 8) + type.encodeToByteArray() + data
    private val header = box("moov", box("mvhd", ints(0, 0, 0, 48000, 0)))

    private fun fragment(start: Int?, frames: Int): ByteArray {
        val tfhd = box("tfhd", ints(8, 1, 1024))
        val tfdt = start?.let { box("tfdt", ints(0, it)) } ?: byteArrayOf()
        return box("moof", box("traf", tfhd + tfdt + box("trun", ints(0, frames))))
    }

    private fun duration(bytes: ByteArray): Long {
        val file = File.createTempFile("duration-", ".m4a")
        return try {
            file.writeBytes(bytes)
            AudioHeaderParser.getExactM4aDurationMs(file)
        } finally {
            file.delete()
        }
    }

    @Test
    fun firstTimestampIsNotPartOfTheDuration() {
        val first = 480000
        assertEquals(3200L, duration(header + fragment(first, 100) + fragment(first + 102400, 50)))
    }

    @Test
    fun audioWithNoTimestampsUsesSampleDurations() {
        assertEquals(3200L, duration(header + fragment(null, 100) + fragment(null, 50)))
    }

    @Test
    fun missingTimestampOnTheFinalFragmentMustNotTruncateAudio() {
        assertEquals(3200L, duration(header + fragment(0, 100) + fragment(null, 50)))
    }

    @Test
    fun restartedTimestampsKeepAllFragments() {
        assertEquals(3200L, duration(header + fragment(0, 100) + fragment(0, 50)))
    }
}

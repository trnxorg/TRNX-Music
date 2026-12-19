package io.github.audiz.trnx

import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Android reads the first sidx as the seek table for the whole file. Combine
 * SoundCloud's single-reference indexes without touching compressed samples.
 * Only the table is kept in memory, even for long mixes.
 */
internal class SoundCloudFragmentIndex(private val output: FileOutputStream, count: Int) {
    private val start = output.channel.position()
    private val table: ByteBuffer
    private var duration = 0L

    init {
        check(count in 1..65535) { invalid }
        table = ByteBuffer.allocate(32 + 12 * count)
        output.write(table.array())
        table.putInt(table.capacity()).putInt(SIDX).putInt(0)
        table.position(30)
        table.putShort(count.toShort())
    }

    fun append(bytes: ByteArray) {
        val data = ByteBuffer.wrap(bytes)
        var pos = 0
        var ticks = 0
        var sap = 0
        var moof = false
        var mdat = false
        while (pos < bytes.size) {
            check(bytes.size - pos >= 8) { invalid }
            val size = data.getInt(pos)
            check(size in 8..(bytes.size - pos)) { invalid }
            when (data.getInt(pos + 4)) {
                SIDX -> {
                    check(ticks == 0 && !moof && size >= 44) { invalid }
                    val version = data.get(pos + 8).toInt()
                    check((version == 0 && size == 44) || (version == 1 && size == 52)) { invalid }
                    val id = data.getInt(pos + 12)
                    val scale = data.getInt(pos + 16)
                    check(id > 0 && scale > 0) { invalid }
                    if (duration == 0L) table.putInt(12, id).putInt(16, scale)
                    check(id == table.getInt(12) && scale == table.getInt(16)) { invalid }
                    val ref = pos + size - 12
                    check(data.getShort(ref - 2).toInt() == 1 && data.getInt(ref) == bytes.size - pos - size) { invalid }
                    ticks = data.getInt(ref + 4)
                    check(ticks > 0) { invalid }
                    sap = data.getInt(ref + 8)
                    // Retain original byte offsets within each fragment.
                    data.putInt(pos + 4, FREE)
                }
                MOOF -> moof = true
                MDAT -> mdat = moof && size > 8
            }
            pos += size
        }
        check(mdat && ticks > 0 && table.remaining() >= 12) { invalid }
        table.putInt(bytes.size).putInt(ticks).putInt(sap)
        duration += ticks
        output.write(bytes)
    }

    fun finish(expectedMs: Long) {
        check(!table.hasRemaining() && abs(duration * 1000 / table.getInt(16) - expectedMs) <= 1500) { invalid }
        val end = output.channel.position()
        output.channel.position(start)
        output.write(table.array())
        output.channel.position(end)
    }

    private companion object {
        const val invalid = "Неполный или неподдерживаемый фрагмент M4A SoundCloud"
        const val SIDX = 0x73696478
        const val FREE = 0x66726565
        const val MOOF = 0x6d6f6f66
        const val MDAT = 0x6d646174
    }
}

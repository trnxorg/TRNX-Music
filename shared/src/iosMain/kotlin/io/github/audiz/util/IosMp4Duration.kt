package io.github.audiz.util

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.AVFoundation.AVURLAsset
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSURL
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseeko
import platform.posix.ftello

@OptIn(ExperimentalForeignApi::class)
internal fun extractIosMp4DurationMs(filePath: String): Long {
    if (filePath.isBlank()) return 0L
    val file = fopen(filePath, "rb") ?: return 0L
    return try {
        if (fseeko(file, 0L, SEEK_END) != 0) return 0L
        val fileLen = ftello(file)
        if (fileLen < 16L) return 0L
        val source = object : Mp4ByteSource {
            override val length: Long = fileLen

            override fun readAt(offset: Long, buffer: ByteArray, count: Int): Int {
                if (count <= 0 || offset < 0L || offset >= fileLen) return 0
                if (fseeko(file, offset, SEEK_SET) != 0) return 0
                val toRead = minOf(count.toLong(), fileLen - offset).toInt()
                if (toRead <= 0) return 0
                return buffer.usePinned { pinned ->
                    fread(pinned.addressOf(0), 1u, toRead.toULong(), file).toInt()
                }
            }
        }
        if (!Mp4DurationParser.isMp4Container(source)) return 0L
        Mp4DurationParser.extractDurationMs(source)
    } catch (_: Throwable) {
        0L
    } finally {
        fclose(file)
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun readIosAudioDurationMs(filePath: String): Long {
    // AVFoundation на фрагментированных YouTube DASH M4A суммирует mvhd+mehd и возвращает 2x длительность,
    // поэтому для MP4-контейнеров сначала читаем длительность напрямую из боксов.
    val mp4DurationMs = extractIosMp4DurationMs(filePath)
    if (mp4DurationMs > 0L) return mp4DurationMs

    return try {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(filePath), options = null)
        val sec = CMTimeGetSeconds(asset.duration)
        if (sec.isNaN() || sec.isInfinite() || sec <= 0.0) 0L else (sec * 1000.0).toLong()
    } catch (_: Throwable) {
        0L
    }
}

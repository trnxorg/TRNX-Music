package io.github.audiz.util

import io.github.audiz.fckcensor.YoutubeAudioSource
import io.github.audiz.fckcensor.YoutubeReadFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias AudioOutput = (ByteArray, Int, Int) -> Unit

/** Sequential reader. Keeps one network block, even when skipping a large media element. */
internal class AudioInput(val size: Long, private val read: suspend (Long) -> ByteArray) {
    var position = 0L
        private set
    private var buffer = ByteArray(0)
    private var index = 0

    private suspend fun refill() {
        currentCoroutineContext().ensureActive()
        require(position < size)
        buffer = read(position)
        require(buffer.isNotEmpty() && buffer.size <= size - position)
        index = 0
    }

    suspend fun byte(): Int {
        if (index == buffer.size) refill()
        position++
        return buffer[index++].toInt() and 255
    }

    suspend fun copy(length: Long, write: AudioOutput?) {
        require(length in 0L..(size - position))
        val end = position + length
        while (position < end) {
            if (index == buffer.size) refill()
            val n = minOf(end - position, (buffer.size - index).toLong()).toInt()
            write?.invoke(buffer, index, n)
            position += n
            index += n
        }
    }

    suspend fun skip(length: Long) = copy(length, null)

    suspend fun bytes(length: Int): ByteArray {
        val result = ByteArray(length)
        var offset = 0
        copy(length.toLong()) { data, from, n ->
            data.copyInto(result, offset, from, from + n)
            offset += n
        }
        return result
    }

    suspend fun opusPacket(length: Int, writer: OggOpus) {
        if (buffer.size - index < length) {
            writer.audio(bytes(length), 0, length)
        } else {
            writer.audio(buffer, index, length)
            index += length
            position += length
        }
    }
}

internal data class AudioTags(
    val title: String, val artist: String, val album: String?, val year: String?, val cover: ByteArray?,
)

/** Metadata is small compared to mdat. Only materialize moov, never a full MP4. */
private suspend fun AudioInput.copyM4a(tags: AudioTags, write: AudioOutput) {
    var foundMoov = false
    var foundMedia = false
    while (position < size) {
        val start = position
        var header = bytes(8)
        val type = header.decodeToString(4, 8)
        var length = 0L
        for (i in 0..3) length = (length shl 8) or (header[i].toLong() and 255)
        when (length) {
            0L -> length = size - start
            1L -> {
                header += bytes(8)
                length = 0L
                for (i in 8..15) length = (length shl 8) or (header[i].toLong() and 255)
            }
        }
        require(length in header.size.toLong()..(size - start))
        val remaining = length - header.size
        if (type == "moov" && length <= 8L * 1024 * 1024) {
            val moov = header + bytes(remaining.toInt())
            val tagged = AudioMetadataTagger.embedM4a(
                moov, tags.title, tags.artist, tags.album, tags.year, tags.cover, beforeMedia = !foundMedia,
            )
            write(tagged, 0, tagged.size)
        } else {
            // Preserve very large sample tables intact instead of allocating them on the heap.
            write(header, 0, header.size)
            copy(remaining, write)
        }
        if (type == "moov") foundMoov = true
        if (type == "mdat" && remaining > 0) foundMedia = true
    }
    require(foundMoov && foundMedia)
}

internal suspend fun YoutubeAudioSource.writeTagged(tags: AudioTags, write: AudioOutput) {
    val input = AudioInput(length, ::read)
    try {
        when (extension) {
            "webm" -> {
                val comments = AudioMetadataTagger.buildVorbisComment(
                    tags.title, tags.artist, tags.album, tags.year, tags.cover,
                )
                WebmOpus(input).remux("OpusTags".encodeToByteArray() + comments, write)
            }
            "m4a" -> input.copyM4a(tags, write)
            else -> throw YoutubeReadFailure("Неподдерживаемый формат аудио YouTube")
        }
        require(input.position == length)
    } catch (e: IllegalArgumentException) {
        throw YoutubeReadFailure("Не удалось прочитать аудиоконтейнер YouTube", e)
    }
}

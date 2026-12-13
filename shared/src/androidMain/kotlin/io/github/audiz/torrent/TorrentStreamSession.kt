package io.github.audiz.torrent

import io.github.audiz.fckcensor.TorrentRegistry
import io.github.audiz.stream.AndroidStreamSession
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Media3 owns the reader. Closing it must not delete an unfinished download. */
internal class TorrentStreamSession(
    private val trackId: String,
    private val onClosed: (AndroidStreamSession) -> Unit,
) : AndroidStreamSession {
    private val closed = AtomicBoolean(false)
    override val isTorrent = true
    private val file by lazy {
        val entry = TorrentRegistry.get(trackId)
        val index = TorrentRegistry.parseVirtualId(trackId)?.second ?: entry?.fileIndex ?: -1
        TorrentEngine.ensureOpen(entry?.magnet ?: trackId, index)
            ?: throw IOException(TorrentRegistry.lastStatus ?: "Не удалось открыть раздачу")
    }

    override val totalSize: Long get() = file.totalSize

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed.get() || position >= totalSize) return -1
        if (length == 0) return 0
        val bytes = TorrentEngine.readAt(file, position, length)
        if (bytes.isEmpty()) throw IOException("Нет данных раздачи на позиции $position")
        bytes.copyInto(buffer, offset)
        return bytes.size
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) onClosed(this)
    }
}

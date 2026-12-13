package io.github.audiz.torrent

import com.frostwire.jlibtorrent.FileStorage
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.TorrentStatus
import io.github.audiz.AppContextHolder
import io.github.audiz.fckcensor.TorrentPieceMath
import io.github.audiz.fckcensor.TorrentRegistry
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Торрент-движок поверх jlibtorrent (libtorrent 2.1, frostwire AAR).
 *
 * Просмотр состава получает только метаданные. Загрузка из диалога
 * использует индекс выбранного файла. Для старого MediaDataSource
 * остаётся отдельный путь чтения по смещению.
 */
object TorrentEngine {

    data class OpenResult(
        val infoHash: String,
        val fileIndex: Int,
        val fileName: String,
        val filePath: String,
        val totalSize: Long,
        val pieceLength: Int,
        /** Первый кусок, пересекающий файл (в координатах всего торрента). */
        val firstPiece: Int,
        /** Смещение файла в общем потоке торрента, байт. */
        val fileOffset: Long,
        val numPieces: Int,
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val session = SessionManager()
    private val openMutex = Mutex()

    /** infoHash(lower) → handle: живые торренты сессии. */
    private val handles = ConcurrentHashMap<String, TorrentHandle>()

    /** infoHash:fileIndex → мета файла. В одной раздаче могут открываться разные треки. */
    private val metas = ConcurrentHashMap<String, OpenResult>()

    private fun metaKey(hash: String, fileIndex: Int): String = "$hash:$fileIndex"

    private fun anyMeta(hash: String): OpenResult? =
        metas.values.firstOrNull { it.infoHash == hash }

    @Volatile
    private var filesDir: File? = null

    internal fun dir(): File {
        filesDir?.let { return it }
        val d = File(AppContextHolder.appContext.cacheDir, "torrent").apply { mkdirs() }
        filesDir = d
        return d
    }

    private fun ensureSession() {
        if (!session.isRunning) {
            session.start()
            AppLogger.i("TorrentEngine", "libtorrent-сессия запущена (DHT enabled)")
        }
    }

    /** infoHash из magnet/реестра → нижний регистр без префиксов. */
    fun normalizeHash(magnetOrHash: String): String {
        val raw = torrentHash(magnetOrHash)
            ?: magnetOrHash.trim().removePrefix("torrent:").substringBefore(':')
        return raw.lowercase()
    }

    private fun magnetUri(magnetOrHash: String, displayName: String?): String {
        if (magnetOrHash.startsWith("magnet:", ignoreCase = true)) return TorrentRegistry.withTrackers(magnetOrHash)
        return TorrentRegistry.magnetOf(magnetOrHash, displayName)
    }

    private fun root(hash: String): File {
        require(hash.matches(Regex("[0-9a-f]{40}"))) { "Нужна magnet-ссылка с BTIH из 40 символов" }
        return File(dir(), hash).apply { mkdirs() }
    }

    // One cached descriptor per hash. The list and the eventual download must refer
    // to the same metadata, even if a different release has the same album name.
    /** A tracker descriptor can contain an account-specific announce URL. Keep it
     * only in the private cache and pass the bare infohash to the rest of the app. */
    internal suspend fun keepDescriptor(bytes: ByteArray): String = openMutex.withLock {
        require(bytes.size in 1..16_777_216)
        val info = TorrentInfo.bdecode(bytes)
        val hash = checkNotNull(info.infoHashV1()?.toHex()).lowercase()
        require(hash.matches(Regex("[a-f0-9]{40}")) && hash.any { it != '0' })
        val target = File(dir(), "$hash.torrent")
        val tmp = File.createTempFile("topic-", ".tmp", dir())
        try {
            tmp.writeBytes(bytes)
            check(tmp.renameTo(target)) { "Не удалось сохранить описание раздачи" }
        } finally { tmp.delete() }
        "magnet:?xt=urn:btih:$hash&trnx=private"
    }

    private suspend fun metadata(magnet: String, hash: String, timeoutSeconds: Int = 45): TorrentInfo {
        val folder = root(hash)
        val descriptor = File(dir(), "$hash.torrent")
        fun checked(bytes: ByteArray): TorrentInfo {
            val info = TorrentInfo.bdecode(bytes)
            require(info.infoHashV1()?.toHex().equals(hash, ignoreCase = true)) { "Раздача не совпадает с magnet" }
            val files = info.files()
            require(files.numFiles() in 1..50000)
            for (i in 0 until files.numFiles()) {
                require(!files.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).nonZero()) { "В раздаче есть ссылки на файлы" }
                require(File(folder, files.filePath(i)).canonicalPath.startsWith(folder.canonicalPath + "/"))
            }
            return info
        }
        if (descriptor.isFile && descriptor.length() in 1L..16_777_216L) {
            runCatching { checked(descriptor.readBytes()) }.getOrNull()?.let { return it }
        }
        check(!magnet.endsWith("&trnx=private")) { "Откройте тему RuTracker заново" }
        val bytes = session.fetchMagnet(magnetUri(magnet, null), timeoutSeconds, folder)
            ?: error("Не удалось получить список файлов от пиров")
        currentCoroutineContext().ensureActive()
        val info = checked(bytes)
        if (bytes.size <= 16_777_216) runCatching { descriptor.writeBytes(bytes) }
        return info
    }

    suspend fun contents(magnet: String, timeoutSeconds: Int = 45): List<TorrentAudioFile> = openMutex.withLock {
        ensureSession()
        val info = metadata(magnet, normalizeHash(magnet), timeoutSeconds)
        val files = info.files()
        (0 until files.numFiles()).mapNotNull { i ->
            if (files.padFileAt(i)) null
            else TorrentAudioFile(i, files.filePath(i), files.fileSize(i)).takeIf { it.isSelectable() }
        }
    }

    suspend fun open(magnetOrHash: String, preferredFileIndex: Int = -1, batch: Set<Int> = emptySet()): OpenResult? =
        openMutex.withLock {
            ensureSession()
            val hash = normalizeHash(magnetOrHash)
            if (batch.isEmpty()) {
                if (preferredFileIndex >= 0) {
                    metas[metaKey(hash, preferredFileIndex)]?.let { return it }
                } else anyMeta(hash)?.let { return it }
            }

            val ti = metadata(magnetOrHash, hash)
            val fs = ti.files()
            val count = fs.numFiles()
            if (preferredFileIndex >= count || count == 0) return null
            val fileIndex = pickFileIndex(fs, count, preferredFileIndex)
            val fileName = fs.fileName(fileIndex)
            val totalSize = fs.fileSize(fileIndex)
            val pieceLength = ti.pieceLength()
            val fileOffset = fs.fileOffset(fileIndex)
            val firstPiece = (fileOffset / pieceLength).toInt()
            val numPieces = ti.numPieces()

            // Качаем только открытые файлы, остальные — игнор. Если пользователь
            // открыл другой трек той же раздачи, прежний файл не отключаем:
            // его DataSource продолжает читаться по собственной мете.
            // Tell libtorrent the entire selection before resuming the first file.
            // Otherwise a completed song can drop the peer before the next song is requested.
            val priorities = Array(count) { if (it in batch) Priority.SEVEN else Priority.IGNORE }
            priorities[fileIndex] = Priority.SEVEN
            metas.values.filter { it.infoHash == hash && it.fileIndex in 0 until count }
                .forEach { priorities[it.fileIndex] = Priority.SEVEN }
            // SessionManager.download adds asynchronously. Keep payload disabled
            // until the handle exists and file priorities have been submitted.
            if (session.find(ti)?.isValid != true) {
                session.download(ti, root(hash), null, priorities, null, TorrentFlags.UPLOAD_MODE)
            }
            val handle = kotlinx.coroutines.withTimeoutOrNull(8_000) {
                var current = session.find(ti)
                while (current?.isValid != true) {
                    delay(50)
                    current = session.find(ti)
                }
                current
            } ?: return null
            handles[hash] = handle
            handle.prioritizeFiles(priorities)
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)
            handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            handle.resume()
            handle.setPieceDeadline(firstPiece, 0)

            val actualSavePath = runCatching { handle.savePath() }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: root(hash).absolutePath
            val meta = OpenResult(
                infoHash = hash,
                fileIndex = fileIndex,
                fileName = fileName,
                // Путь берём из фактического handle, а не предполагаем его:
                // libtorrent может использовать собственный save_path.
                filePath = File(actualSavePath, fs.filePath(fileIndex)).absolutePath,
                totalSize = totalSize,
                pieceLength = pieceLength,
                firstPiece = firstPiece,
                fileOffset = fileOffset,
                numPieces = numPieces,
            )
            metas[metaKey(hash, fileIndex)] = meta
            publishProgress(meta, handle, "Торрент: подготовка «$fileName»…")
            progressLoop(hash, handle, meta)
            AppLogger.i("TorrentEngine", "Открыт торрент $hash, файл #$fileIndex '$fileName' ($totalSize байт), путь ${meta.filePath}")
            meta
        }

    /** Если preferredFileIndex некорректен — самый крупный аудио-файл, иначе самый крупный файл. */
    private fun pickFileIndex(fs: com.frostwire.jlibtorrent.FileStorage, count: Int, preferred: Int): Int {
        if (preferred in 0 until count) return preferred
        var bestAudio = -1
        var bestAudioSize = -1L
        var bestAny = -1
        var bestAnySize = -1L
        for (i in 0 until count) {
            val size = fs.fileSize(i)
            if (size <= 0L) continue
            val name = fs.fileName(i).lowercase()
            if (bestAnySize < size) { bestAny = i; bestAnySize = size }
            if (io.github.audiz.fckcensor.TorrentSearch.isAudioFileName(name) && bestAudioSize < size) {
                bestAudio = i; bestAudioSize = size
            }
        }
        return if (bestAudio >= 0) bestAudio else bestAny.coerceAtLeast(0)
    }

    private fun progressLoop(hash: String, handle: TorrentHandle, meta: OpenResult) {
        scope.launch {
            while (isActive && handles[hash] === handle && handle.isValid) {
                val st = runCatching { handle.status() }.getOrNull() ?: break
                val value = selectedFileProgress(meta, handle)
                val speed = formatSpeed(st.downloadRate().toLong())
                val message = when {
                    value.complete -> "Торрент: файл скачан — ${meta.fileName}"
                    st.numPeers() == 0 -> "Торрент: ${value.percent}% · поиск пиров · $speed"
                    else -> "Торрент: ${value.percent}% · ${st.numPeers()} пиров · $speed"
                }
                publishProgress(meta, handle, message, st, value)
                if (value.complete) break
                delay(800)
            }
        }
    }

    private fun selectedFileProgress(
        meta: OpenResult,
        handle: TorrentHandle,
    ): TorrentPieceMath.Value = TorrentPieceMath.calculate(
        totalSize = meta.totalSize,
        fileOffset = meta.fileOffset,
        pieceLength = meta.pieceLength,
    ) { piece ->
        runCatching { handle.havePiece(piece) }.getOrDefault(false)
    }

    private fun publishProgress(
        meta: OpenResult,
        handle: TorrentHandle,
        message: String,
        status: TorrentStatus? = runCatching { handle.status() }.getOrNull(),
        value: TorrentPieceMath.Value = selectedFileProgress(meta, handle),
    ) {
        TorrentRegistry.publishProgress(
            TorrentRegistry.Progress(
                infoHash = meta.infoHash,
                fileIndex = meta.fileIndex,
                fileName = meta.fileName,
                percent = value.percent,
                downloadedBytes = value.downloadedBytes,
                totalBytes = meta.totalSize,
                peers = status?.numPeers() ?: 0,
                downloadRateBytesPerSecond = status?.downloadRate()?.toLong() ?: 0L,
                message = message,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun formatSpeed(bytesPerSecond: Long): String = when {
        bytesPerSecond >= 1024L * 1024L -> "%.1f МБ/с".format(bytesPerSecond / 1048576.0)
        bytesPerSecond >= 1024L -> "%.0f КБ/с".format(bytesPerSecond / 1024.0)
        else -> "$bytesPerSecond Б/с"
    }

    /** Ждать появления куска [piece], максимум [timeoutMs]. false — не дождались. */
    fun waitPiece(hash: String, piece: Int, timeoutMs: Long = 60_000L): Boolean {
        val handle = handles[hash] ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!handle.isValid) return false
            runCatching { handle.piecePriority(piece, Priority.SEVEN) }
            // Deadline важнее последовательного режима при перемотке: иначе
            // libtorrent продолжает качать начало, а запрошенный кусок ждёт.
            runCatching { handle.setPieceDeadline(piece, 0) }
            if (runCatching { handle.havePiece(piece) }.getOrDefault(false)) return true
            val st = runCatching { handle.status() }.getOrNull()
            if (st != null && (st.state() == TorrentStatus.State.DOWNLOADING ||
                    st.state() == TorrentStatus.State.FINISHED ||
                    st.state() == TorrentStatus.State.SEEDING ||
                    st.state() == TorrentStatus.State.CHECKING_FILES)) {
                // норм, качаем — ждём дальше
            }
            Thread.sleep(120)
        }
        return false
    }

    /**
     * Прочитать [size] байт с позиции [position] файла торрента.
     * Блокирует поток до готовности нужных кусков. IOException при таймауте.
     */
    @Throws(java.io.IOException::class)
    fun readAt(meta: OpenResult, position: Long, size: Int): ByteArray {
        val hash = meta.infoHash
        if (position < 0 || position >= meta.totalSize) return ByteArray(0)
        val end = minOf(position + size, meta.totalSize)
        val want = (end - position).toInt()
        val fileEnd = meta.fileOffset + meta.totalSize
        val lastPiece = ((fileEnd - 1) / meta.pieceLength).toInt()
        val firstNeeded = ((meta.fileOffset + position) / meta.pieceLength).toInt()
        val lastNeeded = ((meta.fileOffset + end - 1) / meta.pieceLength).toInt()

        // просим куски заранее: текущие + следующие 4 (опережающая загрузка)
        handles[hash]?.let { h ->
            for (p in firstNeeded..minOf(lastNeeded + 4, lastPiece)) {
                runCatching { h.piecePriority(p, Priority.SEVEN) }
            }
        }
        for (p in firstNeeded..lastNeeded) {
            if (!waitPiece(hash, p)) {
                val handle = handles[hash]
                val status = handle?.let { runCatching { it.status() }.getOrNull() }
                if (handle != null) {
                    publishProgress(
                        meta,
                        handle,
                        "Торрент: кусок $p не получен · ${status?.numPeers() ?: 0} пиров",
                        status,
                    )
                }
                throw java.io.IOException(
                    "Кусок $p не скачался за минуту; пиров: ${status?.numPeers() ?: 0}",
                )
            }
        }

        val file = File(meta.filePath)
        if (!file.isFile) throw java.io.IOException("Файл раздачи не найден: ${meta.filePath}")
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(position)
            val buf = ByteArray(want)
            var read = 0
            while (read < want) {
                val n = raf.read(buf, read, want - read)
                if (n < 0) break
                read += n
            }
            if (read != want) {
                throw java.io.IOException(
                    "Короткое чтение раздачи: $read из $want байт, позиция $position",
                )
            }
            return buf
        }
    }

    /** Файл полностью скачан? Проверяются куски выбранного файла, а не
     *  finish-флаг всей раздачи: остальные файлы могут быть выключены. */
    fun isComplete(meta: OpenResult): Boolean {
        val handle = handles[meta.infoHash]
        if (handle == null || !handle.isValid) return false
        return selectedFileProgress(meta, handle).complete
    }

    /** Сколько процентов выбранного файла скачано (0..100). */
    fun progressPercent(meta: OpenResult): Int {
        val handle = handles[meta.infoHash] ?: return if (isComplete(meta)) 100 else 0
        return selectedFileProgress(meta, handle).percent
    }

    /** Отдать handle (для докачки «Скачать с торрента» уже открытого). */
    fun ensureOpen(magnetOrHash: String, preferredFileIndex: Int = -1): OpenResult? {
        val hash = normalizeHash(magnetOrHash)
        if (preferredFileIndex >= 0) {
            metas[metaKey(hash, preferredFileIndex)]?.let { return it }
        } else {
            anyMeta(hash)?.let { return it }
        }
        return runBlockingIO { open(magnetOrHash, preferredFileIndex) }
    }

    private fun <T> runBlockingIO(block: suspend () -> T): T =
        kotlinx.coroutines.runBlocking(Dispatchers.IO) { block() }

    /** Освободить торрент (при закрытии data source / очистке реестра). */
    fun release(hash: String) {
        handles.remove(hash)?.let { h ->
            runCatching { h.pause() }
            runCatching { session.remove(h) }
        }
        metas.entries.removeAll { (_, meta) -> meta.infoHash == hash }
    }

    /** Удалить открытые файлы раздачи с диска и убрать задачу из сессии. */
    fun delete(hashOrMagnet: String): Boolean {
        val hash = normalizeHash(hashOrMagnet)
        val openedFiles = metas.values.filter { it.infoHash == hash }.map { File(it.filePath) }.distinct()
        if (!hash.matches(Regex("[0-9a-f]{40}"))) return false
        val descriptor = File(dir(), "$hash.torrent")
        if (openedFiles.isEmpty() && !descriptor.exists()) return false
        release(hash)
        var deleted = !descriptor.exists() || descriptor.delete()
        val root = dir().canonicalFile
        for (file in openedFiles) {
            if (!file.canonicalPath.startsWith(root.path + "/" + hash + "/")) {
                deleted = false
                continue
            }
            if (file.exists() && !file.delete()) deleted = false
            var parent = file.parentFile
            while (parent != null && parent.canonicalFile != root && parent.listFiles()?.isEmpty() == true) {
                parent.delete()
                parent = parent.parentFile
            }
        }
        return deleted
    }

    fun shutdown() {
        runCatching { if (session.isRunning) session.stop() }
        handles.clear()
        metas.clear()
    }
}

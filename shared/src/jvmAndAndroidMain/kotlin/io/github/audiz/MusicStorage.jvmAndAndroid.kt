package io.github.audiz

import io.github.audiz.models.EditorialShowcaseData
import io.github.audiz.models.FolderItem
import io.github.audiz.models.WavePersonalCatalog
import io.github.audiz.models.FolderListing
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.util.AppLogger
import io.github.audiz.util.AudioHeaderParser
import io.github.audiz.fckcensor.YoutubeAudioSource
import io.github.audiz.fckcensor.YoutubeReadFailure
import io.github.audiz.util.AudioTags
import io.github.audiz.util.writeTagged
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile

internal fun temporaryTextFile(target: File, nonce: Long = System.nanoTime()): File {
    val extension = target.extension.takeIf { it.isNotBlank() } ?: "json"
    val baseName = target.nameWithoutExtension.ifBlank { "cache" }
    // В общей Music Android/FUSE запрещает создавать скрытые .*.tmp. Имя
    // остаётся видимым и сохраняет исходное расширение до атомарного rename.
    return File(target.parentFile, "$baseName.$nonce.tmp.$extension")
}

internal actual fun writeTextFileAtomic(path: String, text: String): Boolean {
    val target = File(path)
    target.parentFile?.mkdirs()
    val nonce = System.nanoTime()
    val tmp = temporaryTextFile(target, nonce)
    val extension = target.extension.takeIf { it.isNotBlank() } ?: "json"
    val backup = File(target.parentFile, "${target.nameWithoutExtension.ifBlank { "cache" }}.$nonce.backup.$extension")
    return try {
        FileOutputStream(tmp).use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.flush()
            stream.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            // Linux/Android заменяет target напрямую. На Windows сначала убираем
            // прежнюю версию в backup, но никогда не удаляем её перед успешной
            // публикацией новой: при сбое прежний JSON можно вернуть на место.
            if (!target.isFile) throw IllegalStateException("Не удалось опубликовать ${target.name}")
            if (!target.renameTo(backup)) throw IllegalStateException("Не удалось сохранить прежнюю версию ${target.name}")
            if (tmp.renameTo(target)) {
                if (!backup.delete()) AppLogger.w("MusicStorage", "Остался резервный файл ${backup.absolutePath}")
            } else {
                val restored = backup.renameTo(target)
                throw IllegalStateException(
                    "Не удалось опубликовать ${target.name}; прежняя версия " +
                        if (restored) "восстановлена" else "сохранена в ${backup.absolutePath}",
                )
            }
        }
        true
    } catch (e: Exception) {
        AppLogger.e("MusicStorage", "Ошибка записи файла $path: ${e.message}", e)
        false
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}

internal actual fun fileLastModifiedMs(path: String): Long? {
    val file = File(path)
    return if (file.isFile) file.lastModified() else null
}

internal actual fun listFileNames(dirPath: String): List<String> =
    File(dirPath).listFiles()?.filter { it.isFile }?.map { it.name }.orEmpty()

internal actual fun deleteRegularFile(path: String): Boolean {
    val file = File(path)
    return file.isFile && file.delete()
}

internal actual fun localPlaylistsFallbackDir(): String? = null

private fun cleanUpEmptyDir(dir: File?, basePath: String) {
    if (dir == null || !dir.isDirectory) return
    val base = File(basePath).canonicalFile
    val hq = File(base, "HQ").canonicalFile
    val lq = File(base, "LQ").canonicalFile
    val yamsync = File(base, "YamSync").canonicalFile
    val playlists = File(base, "playlists").canonicalFile
    val cache = File(base, "playlists_cache").canonicalFile
    val current = dir.canonicalFile

    if (current == base || current == hq || current == lq || current == yamsync || current == playlists || current == cache) return

    val contents = dir.listFiles()
    if (contents != null && contents.isEmpty()) {
        dir.delete()
        println("MusicStorage: Удалена пустая папка: ${dir.absolutePath}")
    }
}

private val LOCAL_AUDIO_EXTENSIONS = setOf("m4a", "mp4", "flac", "mp3", "aac", "opus", "wav", "ogg", "webm")
private val LOCAL_AUDIO_SUFFIXES = LOCAL_AUDIO_EXTENSIONS.map { ".$it" }

private fun detectedAudioFormat(header: ByteArray, read: Int, extension: String): String? {
    fun ascii(offset: Int, length: Int): String = if (read >= offset + length) {
        String(header, offset, length, Charsets.US_ASCII)
    } else ""
    return when {
        read >= 4 && ascii(0, 4) == "fLaC" -> "FLAC"
        read >= 8 && ascii(4, 4) == "ftyp" -> "M4A/MP4"
        read >= 12 && ascii(0, 4) == "RIFF" && ascii(8, 4) == "WAVE" -> "WAV"
        read >= 4 && ascii(0, 4) == "OggS" -> if (extension == "opus") "Opus/Ogg" else "Ogg"
        read >= 4 && header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte() -> "WebM"
        read >= 3 && ascii(0, 3) == "ID3" -> "MP3"
        read >= 2 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0 ->
            if (extension == "aac") "AAC/ADTS" else "MP3"
        else -> null
    }
}

actual fun inspectLocalAudioFile(path: String): LocalAudioFileInfo {
    val resolved = resolveLocalPath(path)
    val file = File(resolved)
    if (!file.isFile) return LocalAudioFileInfo(resolved, error = "Файл не найден")
    val size = file.length()
    if (size <= 0L) return LocalAudioFileInfo(resolved, sizeBytes = 0L, error = "Файл пуст")
    return try {
        val header = ByteArray(16)
        val read = FileInputStream(file).use { it.read(header) }
        val extension = file.extension.lowercase()
        val format = detectedAudioFormat(header, read, extension)
            ?: return LocalAudioFileInfo(
                resolved, sizeBytes = size,
                error = "Не распознан аудиоконтейнер: возможен HTML/JSON-ответ или повреждённый файл",
            )
        val durationMs = AudioHeaderParser.extractAudioDuration(file)
        // Для ADTS/AAC без контейнера длительность не всегда recoverable; сигнатуру всё равно проверяем.
        if (durationMs <= 0L && extension != "aac") {
            return LocalAudioFileInfo(
                resolved, format = format, sizeBytes = size,
                error = "Не читается длительность: файл может быть недописан или повреждён",
            )
        }
        val bitrate = if (durationMs > 0L && size <= Long.MAX_VALUE / 8L) {
            ((size * 8L) / durationMs).toInt().takeIf { it in 1..100_000 }
        } else null
        LocalAudioFileInfo(resolved, format, size, durationMs, bitrate)
    } catch (e: Exception) {
        LocalAudioFileInfo(resolved, sizeBytes = size, error = "Ошибка чтения аудио: ${e.message ?: e::class.simpleName}")
    }
}

internal fun temporaryAudioFile(outputFile: File, nonce: Long = System.nanoTime()): File {
    val extension = outputFile.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
    val baseName = outputFile.nameWithoutExtension.ifBlank { "track" }
    // В общей Music на Android нельзя создавать неподдерживаемый тип .part.
    // Временный файл остаётся видимым аудио того же типа до атомарного rename.
    return File(outputFile.parentFile, "$baseName.$nonce.part$extension")
}

private fun isStorageWritePermissionFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    val visited = mutableSetOf<Throwable>()
    while (current != null && visited.add(current)) {
        val message = current.message.orEmpty().lowercase()
        if (current is java.io.IOException && (
                "eperm" in message || "eacces" in message ||
                    "operation not permitted" in message || "permission denied" in message ||
                    "read-only file system" in message
                )
        ) return true
        current = current.cause
    }
    return false
}

internal fun selectStorageFallbackBase(
    basePath: String,
    defaultRoot: String,
    additionalRoots: List<String>,
): String? {
    val base = File(basePath)
    val originalCanonical = runCatching { base.canonicalPath }.getOrDefault(base.absolutePath)
    val roots = listOf(defaultRoot) + additionalRoots
    return roots.asSequence().map { it.trim() }.filter { it.isNotBlank() }.map { root ->
        if (base.name.equals("HQ", true) || base.name.equals("LQ", true) ||
            base.name.equals("YamSync", true) || base.name.equals("Torrent", true)
        ) File(root, base.name) else File(root)
    }.firstOrNull { fallback ->
        val fallbackCanonical = runCatching { fallback.canonicalPath }.getOrDefault(fallback.absolutePath)
        fallbackCanonical != originalCanonical
    }?.absolutePath
}

private fun storageFallbackBase(basePath: String): String? = selectStorageFallbackBase(
    basePath = basePath,
    defaultRoot = getDefaultMusicDir(),
    // На Android здесь после общей Music идут app-specific external/internal
    // каталоги. Раньше fallback повторял общую Music и получал тот же EPERM.
    additionalRoots = additionalMusicStorageDirs(),
)

/** Публикация без предварительного удаления существующего файла. */
private fun publishTrackFile(part: File, outputFile: File) {
    if (part.renameTo(outputFile)) return
    if (!outputFile.isFile) {
        throw IllegalStateException("Не удалось завершить запись файла: ${outputFile.name}")
    }
    val extension = outputFile.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
    val backup = File(
        outputFile.parentFile,
        "${outputFile.nameWithoutExtension.ifBlank { "track" }}.${System.nanoTime()}.backup$extension",
    )
    if (!outputFile.renameTo(backup)) {
        throw IllegalStateException("Не удалось сохранить прежнюю версию: ${outputFile.name}")
    }
    if (part.renameTo(outputFile)) {
        if (!backup.delete()) AppLogger.w("MusicStorage", "Остался резервный файл ${backup.absolutePath}")
    } else {
        val restored = backup.renameTo(outputFile)
        throw IllegalStateException(
            "Не удалось завершить запись файла: ${outputFile.name}; прежняя версия " +
                if (restored) "восстановлена" else "сохранена в ${backup.absolutePath}",
        )
    }
}

actual fun canWriteMusicFolder(path: String): Boolean {
    val directory = File(path)
    if (!directory.isAbsolute || !directory.isDirectory) return false
    return try {
        val probe = File.createTempFile("trnx-folder-", ".mp3", directory)
        try {
            probe.outputStream().use { it.write(0) }
        } finally {
            probe.delete()
        }
        true
    } catch (_: Exception) {
        false
    }
}

private fun writeTrackAtomically(outputFile: File, bytes: ByteArray, expectedDurationMs: Long): File {
    val parent = outputFile.parentFile ?: throw IllegalArgumentException("Не указана папка для сохранения")
    if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
        throw IllegalStateException("Не удалось создать папку: ${parent.absolutePath}")
    }
    val part = temporaryAudioFile(outputFile)
    try {
        FileOutputStream(part).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
        val inspection = inspectLocalAudioFile(part.absolutePath)
        if (!inspection.isValid) throw IllegalStateException(inspection.error)
        io.github.audiz.download.audioDurationMismatchError(expectedDurationMs, inspection.durationMs)?.let { error(it) }
        // Android/Linux renameTo атомарно заменяет файл в той же файловой системе.
        // Если платформа этого не позволяет, прежняя версия сначала уходит в backup
        // и восстанавливается при ошибке, а не удаляется до успешной публикации.
        publishTrackFile(part, outputFile)
        return outputFile
    } finally {
        if (part.exists()) part.delete()
    }
}

internal expect fun notifyMusicScanner(path: String)

/** No private storage fallback here: exported audio must be readable by other players. */
internal actual suspend fun writeYoutubeFile(
    path: String, audio: YoutubeAudioSource, tags: AudioTags,
    expectedDurationMs: Long, beforePublish: () -> Unit,
): LocalAudioFileInfo {
    return publishAudioFile(path, audio.length, expectedDurationMs, beforePublish) { output ->
        audio.writeTagged(tags, output::write)
    }
}

internal suspend fun publishAudioFile(
    path: String, length: Long, expectedDurationMs: Long, beforePublish: () -> Unit,
    write: suspend (java.io.OutputStream) -> Unit,
): LocalAudioFileInfo {
    val target = File(path)
    val dir = requireNotNull(target.parentFile)
    check(dir.isDirectory || dir.mkdirs()) { "Не удалось создать папку для музыки" }
    check(!target.exists()) { "Файл уже существует — $path" }
    val space = dir.usableSpace
    check(space <= 0L || space >= length) { "Недостаточно места для записи" }
    // Android shared Music needs a permitted audio suffix. Both library scans ignore this pattern.
    val part = File(dir, "yam-download.${System.nanoTime()}.part.${target.extension}")
    check(part.createNewFile()) { "Не удалось создать временный файл" }
    try {
        FileOutputStream(part).use { stream ->
            val output = stream.buffered(128 * 1024)
            write(output)
            output.flush()
            stream.fd.sync()
        }
        val info = inspectLocalAudioFile(part.absolutePath)
        if (!info.isValid) throw YoutubeReadFailure(info.error ?: "Файл не прошёл проверку")
        io.github.audiz.download.audioDurationMismatchError(expectedDurationMs, info.durationMs)?.let {
            throw YoutubeReadFailure(it)
        }
        currentCoroutineContext().ensureActive()
        beforePublish()
        // Same directory, no overwrite and no second copy on the card.
        java.nio.file.Files.move(part.toPath(), target.toPath())
        io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
        notifyMusicScanner(target.absolutePath)
        return info.copy(path = target.absolutePath)
    } finally {
        if (part.exists()) part.delete()
    }
}

actual fun saveVerifiedTrackFile(
    basePath: String,
    artist: String,
    fileName: String,
    bytes: ByteArray,
    expectedDurationMs: Long,
): LocalAudioFileInfo {
    val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
    val outputFile = File(File(basePath, cleanArtist), sanitizeKeepSpaces(fileName))
    val saved = try {
        writeTrackAtomically(outputFile, bytes, expectedDurationMs)
    } catch (e: Exception) {
        if (!isStorageWritePermissionFailure(e)) throw e
        val fallbackBase = storageFallbackBase(basePath) ?: throw e
        AppLogger.w(
            "MusicStorage",
            "Android запретил запись в ${outputFile.absolutePath}; сохраняю в папку приложения: $fallbackBase",
        )
        writeTrackAtomically(File(File(fallbackBase, cleanArtist), outputFile.name), bytes, expectedDurationMs)
    }
    io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
    val inspected = inspectLocalAudioFile(saved.absolutePath)
    println("MusicStorage: Проверен и сохранён файл: ${saved.absolutePath}")
    return inspected
}

actual fun saveTrackFile(basePath: String, artist: String, fileName: String, bytes: ByteArray) {
    val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
    val outputFile = File(File(basePath, cleanArtist), sanitizeKeepSpaces(fileName))
    // Общий экспорт может содержать старые/редкие контейнеры: здесь важна атомарность,
    // а строгая проверка выполняется только у новых сетевых загрузок через saveVerifiedTrackFile.
    val parent = outputFile.parentFile ?: throw IllegalArgumentException("Не указана папка для сохранения")
    if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
        throw IllegalStateException("Не удалось создать папку: ${parent.absolutePath}")
    }
    val part = temporaryAudioFile(outputFile)
    try {
        FileOutputStream(part).use { stream ->
            stream.write(bytes)
            stream.flush()
            stream.fd.sync()
        }
        publishTrackFile(part, outputFile)
    } finally {
        if (part.exists()) part.delete()
    }
    io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
    println("MusicStorage: Сохранён файл: ${outputFile.absolutePath}")
}

actual fun openTrackFileWriter(basePath: String, artist: String, fileName: String): TrackFileWriter {
    val artistDir = File(basePath, sanitizeDirName(artist.ifBlank { "Unknown Artist" }))
    if (!artistDir.exists()) artistDir.mkdirs()
    val outputFile = File(artistDir, sanitizeKeepSpaces(fileName))
    val stream = outputFile.outputStream().buffered(128 * 1024)
    return object : TrackFileWriter {
        override fun write(buffer: ByteArray, length: Int) = stream.write(buffer, 0, length)
        override fun close() {
            stream.close()
            io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
        }
        override fun abort() {
            runCatching { stream.close() }
            outputFile.delete()
        }
    }
}

actual fun saveTrackToFolder(targetDir: String, fileName: String, bytes: ByteArray): String? {
    return try {
        val dir = File(targetDir)
        if (!dir.exists()) dir.mkdirs()
        val destFile = File(dir, sanitizeKeepSpaces(fileName))
        destFile.writeBytes(bytes)
        io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
        println("MusicStorage: Файл сохранён напрямую в папку: ${destFile.absolutePath}")
        destFile.absolutePath
    } catch (e: Exception) {
        println("MusicStorage: ❌ Ошибка сохранения в папку: ${e.message}")
        null
    }
}

actual fun copyFileToFolder(sourceFilePath: String, targetDir: String, destFileName: String?): String? {
    return try {
        val src = File(sourceFilePath)
        if (!src.exists()) return null
        val dir = File(targetDir)
        if (!dir.exists()) dir.mkdirs()
        val finalName = sanitizeKeepSpaces(destFileName ?: src.name)
        val destFile = File(dir, finalName)
        src.copyTo(destFile, overwrite = true)
        println("MusicStorage: Файл скопирован в папку: ${destFile.absolutePath}")
        destFile.absolutePath
    } catch (e: Exception) {
        println("MusicStorage: ❌ Ошибка копирования в папку: ${e.message}")
        null
    }
}

actual fun saveFileToDirectPath(destFilePath: String, bytes: ByteArray): String? {
    return try {
        val destFile = File(destFilePath)
        destFile.parentFile?.mkdirs()
        destFile.writeBytes(bytes)
        println("MusicStorage: Файл сохранён по пути: ${destFile.absolutePath}")
        destFile.absolutePath
    } catch (e: Exception) {
        println("MusicStorage: ❌ Ошибка сохранения по прямому пути: ${e.message}")
        null
    }
}

actual fun copyFileToDirectPath(sourceFilePath: String, destFilePath: String): String? {
    return try {
        val src = File(sourceFilePath)
        if (!src.exists()) return null
        val destFile = File(destFilePath)
        destFile.parentFile?.mkdirs()
        src.copyTo(destFile, overwrite = true)
        println("MusicStorage: Файл скопирован по прямому пути: ${destFile.absolutePath}")
        destFile.absolutePath
    } catch (e: Exception) {
        println("MusicStorage: ❌ Ошибка копирования по прямому пути: ${e.message}")
        null
    }
}

actual fun resolveLocalPath(path: String): String {
    val clean = path.trim().removePrefix("local:").removePrefix("file://").removePrefix("file:")
    if (clean.isBlank()) return ""

    return try {
        val rawFile = File(clean)
        if (rawFile.exists() && rawFile.isFile) return rawFile.absolutePath

        val normalized = clean.replace('\\', '/')
        val fileName = normalized.substringAfterLast('/')
        val parentName = normalized.substringBeforeLast('/', "").substringAfterLast('/').takeIf { it.isNotBlank() }
        val baseName = fileName.substringBeforeLast('.')

        val baseMusic = loadMusicStoragePath()?.takeIf { runCatching { File(it).exists() }.getOrDefault(false) } ?: getDefaultMusicDir()
        val baseDir = File(baseMusic)
        if (!baseDir.exists()) return rawFile.absolutePath

        val candidateDirs = mutableListOf<File>()
        candidateDirs.add(baseDir)
        candidateDirs.add(File(baseDir, "YamSync"))
        candidateDirs.add(File(baseDir, "HQ"))
        candidateDirs.add(File(baseDir, "LQ"))

        if (!parentName.isNullOrBlank() && parentName != "HQ" && parentName != "LQ" && parentName != "YamSync") {
            candidateDirs.add(File(baseDir, parentName))
            candidateDirs.add(File(baseDir, "YamSync/$parentName"))
            candidateDirs.add(File(baseDir, "HQ/$parentName"))
            candidateDirs.add(File(baseDir, "LQ/$parentName"))
            val sanitizedParent = sanitizeDirName(parentName)
            if (sanitizedParent != parentName) {
                candidateDirs.add(File(baseDir, sanitizedParent))
                candidateDirs.add(File(baseDir, "YamSync/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "HQ/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "LQ/$sanitizedParent"))
            }
        }

        // Извлекаем возможного артиста из имени файла вида "Исполнитель — Название.mp3"
        val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")
        for (delim in delimiters) {
            if (fileName.contains(delim)) {
                val potentialArtist = fileName.split(delim, limit = 2)[0].trim()
                if (potentialArtist.isNotBlank() && potentialArtist != parentName) {
                    candidateDirs.add(File(baseDir, potentialArtist))
                    candidateDirs.add(File(baseDir, "YamSync/$potentialArtist"))
                    candidateDirs.add(File(baseDir, "HQ/$potentialArtist"))
                    candidateDirs.add(File(baseDir, "LQ/$potentialArtist"))
                    val sanArtist = sanitizeDirName(potentialArtist)
                    if (sanArtist != potentialArtist) {
                        candidateDirs.add(File(baseDir, sanArtist))
                        candidateDirs.add(File(baseDir, "YamSync/$sanArtist"))
                        candidateDirs.add(File(baseDir, "HQ/$sanArtist"))
                        candidateDirs.add(File(baseDir, "LQ/$sanArtist"))
                    }
                }
                break
            }
        }

        val extList = LOCAL_AUDIO_SUFFIXES
        val candidateFileNames = mutableListOf<String>()
        candidateFileNames.add(fileName)
        for (ext in extList) {
            candidateFileNames.add("$baseName$ext")
        }

        // Проверяем каждого кандидата в подготовленных директориях без рекурсивного сканирования
        for (dir in candidateDirs.distinct()) {
            if (!dir.exists() || !dir.isDirectory) continue
            for (name in candidateFileNames.distinct()) {
                val f = File(dir, name)
                if (f.exists() && f.isFile) return f.absolutePath
            }
        }

        rawFile.absolutePath
    } catch (_: Throwable) {
        clean
    }
}

actual fun trackFileExists(basePath: String, artist: String, fileName: String): Boolean {
    return try {
        val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
        val file = File(File(basePath, cleanArtist), fileName)
        if (file.exists() && file.isFile) return true
        val direct = File(basePath, fileName)
        if (direct.exists() && direct.isFile) return true
        val resolved = resolveLocalPath(file.absolutePath)
        if (resolved.isNotBlank()) File(resolved).exists() else false
    } catch (_: Throwable) {
        false
    }
}

actual fun localFileExists(filePath: String): Boolean {
    if (filePath.isBlank()) return false
    return try {
        val file = File(filePath)
        if (file.exists() && file.isFile) return true
        val resolved = resolveLocalPath(filePath)
        if (resolved.isNotBlank()) File(resolved).exists() else false
    } catch (_: Throwable) {
        false
    }
}

actual fun isDirectory(path: String): Boolean {
    if (path.isBlank()) return false
    return try {
        val f = File(path)
        f.exists() && f.isDirectory
    } catch (_: Throwable) {
        false
    }
}

actual fun readTextFile(path: String): String? {
    if (path.isBlank()) return null
    return try {
        val f = File(path)
        if (f.exists() && f.isFile) f.readText() else null
    } catch (e: Exception) {
        println("MusicStorage: Ошибка чтения файла $path: ${e.message}")
        null
    }
}

private fun musicScanRoots(basePath: String): List<File> {
    val additional = additionalMusicStorageDirs()
    if (additional.isEmpty()) return listOf(File(basePath))
    return buildList {
        add(basePath)
        add(getDefaultMusicDir())
        addAll(additional)
    }.filter { it.isNotBlank() }
        .map(::File)
        .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
}

private fun downloadDisplayName(file: File): String =
    if ("/Torrent/" in file.invariantSeparatorsPath) file.nameWithoutExtension
    else io.github.audiz.player.titleWithoutDownloadId(file.nameWithoutExtension)

private val temporaryDownloadName = Regex("""yam-download\.-?\d+\.part\.[a-z0-9]+""", RegexOption.IGNORE_CASE)

actual fun scanDownloadedTrackPaths(basePath: String): List<String> {
    val rootDirs = musicScanRoots(basePath).filter { it.exists() && it.isDirectory }
    if (rootDirs.isEmpty()) return emptyList()
    val supportedExtensions = LOCAL_AUDIO_EXTENSIONS
    return rootDirs.flatMap { rootDir ->
        try {
            rootDir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in supportedExtensions && !temporaryDownloadName.matches(it.name) }
                .map { it.absolutePath.replace('\\', '/') }
                .toList()
        } catch (_: Throwable) {
            emptyList()
        }
    }.distinct()
}

actual fun scanDownloadedTracks(basePath: String): List<FullTrackInfo> {
    val rootDirs = musicScanRoots(basePath).filter { it.exists() && it.isDirectory }
    if (rootDirs.isEmpty()) return emptyList()
    val rootNames = rootDirs.mapTo(mutableSetOf()) { it.name.lowercase() }

    val supportedExtensions = LOCAL_AUDIO_EXTENSIONS
    val foundTracks = mutableListOf<FullTrackInfo>()
    val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")

    val fileLengths = mutableMapOf<String, Long>()
    val fileModifiedTimes = mutableMapOf<String, Long>()

    try {
        val audioFiles = rootDirs.flatMap { rootDir ->
            rootDir.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in supportedExtensions && !temporaryDownloadName.matches(it.name) }
                .toList()
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        for (file in audioFiles) {
            try {
            fileLengths[file.absolutePath] = file.length()
            fileModifiedTimes[file.absolutePath] = file.lastModified()
            val meta = io.github.audiz.util.AudioHeaderParser.extractAudioMetadata(file)
            val rawName = downloadDisplayName(file)
            var artist = meta.artist?.takeIf { it.isNotBlank() } ?: ""
            var title = meta.title?.takeIf { it.isNotBlank() } ?: rawName

            if (artist.isBlank() || title == rawName) {
                for (delim in delimiters) {
                    if (rawName.contains(delim)) {
                        val parts = rawName.split(delim, limit = 2)
                        if (artist.isBlank()) artist = parts[0].trim()
                        if (title == rawName) title = parts[1].trim()
                        break
                    }
                }
            }

            if (artist.isBlank()) {
                val parent = file.parentFile?.name?.trim() ?: ""
                val ignoreParents = setOf(
                    "hq", "lq", "yamsync", "music", "yandexdownloader", "download", "downloads",
                ) + rootNames
                if (parent.isNotBlank() && parent.lowercase() !in ignoreParents) {
                    artist = parent
                } else {
                    artist = "Unknown Artist"
                }
            }

            val normalizedPath = file.absolutePath.replace('\\', '/')
            val isYamSync = normalizedPath.contains("/YamSync/", ignoreCase = true)
            val isHQ = normalizedPath.contains("/HQ/", ignoreCase = true) || normalizedPath.endsWith("/HQ", ignoreCase = true)
            val isLQ = normalizedPath.contains("/LQ/", ignoreCase = true) || normalizedPath.endsWith("/LQ", ignoreCase = true)
            val albumQuality = when {
                "/Torrent/" in normalizedPath -> "Скачано (торрент)"
                isYamSync -> "YamSync (P2P)"
                isHQ -> "Скачано (HQ)"
                isLQ -> "Скачано (LQ)"
                else -> "На диске (${file.extension.uppercase()})"
            }

            val durationMs = extractAudioDuration(file)

            foundTracks.add(
                FullTrackInfo(
                    id = "local:${file.absolutePath}",
                    realId = file.absolutePath,
                    title = title,
                    available = true,
                    durationMs = durationMs,
                    artists = listOf(FullArtistInfo(id = 0L, name = artist)),
                    albums = listOf(FullAlbumInfo(
                        id = 0L,
                        title = meta.album?.takeIf { it.isNotBlank() } ?: albumQuality,
                    )),
                    coverUri = "local:${file.absolutePath}"
                )
            )
            } catch (e: Exception) {
                // Один нечитаемый файл не должен скрывать остальную библиотеку.
                AppLogger.e("MusicStorage", "Пропущен повреждённый файл ${file.absolutePath}: ${e.message}", e)
            }
        }
    } catch (e: Exception) {
        AppLogger.e("MusicStorage", "Ошибка при сканировании $basePath: ${e.message}", e)
    }

    // Дедупликация: если один и тот же трек есть и в HQ, и в LQ — выбираем версию HQ (или с большим размером)
    val deduplicated = foundTracks.groupBy { track ->
        val path = track.realId.orEmpty().replace('\\', '/')
        // Different torrents, versions and manual choices can share the same audio tags.
        if ("/Torrent/" in path) return@groupBy "torrent" to path
        val name = path.substringAfterLast('/').substringBeforeLast('.')
        if (io.github.audiz.player.titleWithoutDownloadId(name) != name) return@groupBy "file" to name
        val artistKey = track.artists.firstOrNull()?.name?.trim()?.lowercase() ?: ""
        val titleKey = track.title.trim().lowercase()
        artistKey to titleKey
    }.values.map { group ->
        if (group.size == 1) {
            group.first()
        } else {
            group.maxWithOrNull(
                compareBy<FullTrackInfo> { it.albums.firstOrNull()?.title?.contains("HQ") == true }
                    .thenBy { fileLengths[it.realId ?: ""] ?: 0L }
            ) ?: group.first()
        }
    }

    return deduplicated.sortedWith(
        compareByDescending<FullTrackInfo> { fileModifiedTimes[it.realId ?: ""] ?: 0L }
            .thenBy { it.artists.firstOrNull()?.name?.trim()?.lowercase() ?: "" }
            .thenBy { it.title.trim().lowercase() }
    )
}

private fun extractAudioDuration(file: File): Long {
    return io.github.audiz.util.AudioHeaderParser.extractAudioDuration(file)
}

actual fun exportPlaylistToM3u8(basePath: String, playlist: LocalPlaylist, tracks: List<FullTrackInfo>): String {
    if (basePath.isBlank()) return ""
    try {
        val dir = File(basePath, "playlists")
        if (!dir.exists()) dir.mkdirs()
        val safeName = sanitizePlaylistFileName(playlist.title.ifBlank { "Playlist" })
        val file = File(dir, "$safeName.m3u8")
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#PLAYLIST:${playlist.title}\n\n")
        for (track in tracks) {
            val durationSec = (track.durationMs / 1000L).coerceAtLeast(0L)
            val artist = track.artists.firstOrNull()?.name ?: "Unknown Artist"
            sb.append("#EXTINF:$durationSec,$artist - ${track.title}\n")
            val path = track.realId?.ifBlank { track.id.removePrefix("local:") } ?: track.id.removePrefix("local:")
            sb.append("$path\n")
        }
        file.writeText(sb.toString())
        println("MusicStorage: Экспортирован плейлист M3U8: ${file.absolutePath}")
        return file.absolutePath
    } catch (e: Exception) {
        println("MusicStorage: Ошибка экспорта M3U8: ${e.message}")
        return ""
    }
}

actual fun getTracksFromLocalPaths(paths: List<String>): List<FullTrackInfo> {
    val results = mutableListOf<FullTrackInfo>()
    val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")
    var cachedNameIndex: Map<String, File>? = null

    for (p in paths) {
        val resolved = resolveLocalPath(p)
        var file = File(resolved)
        if (!file.exists() || !file.isFile) {
            val fileName = p.substringAfterLast('/').substringAfterLast('\\')
            if (fileName.isNotBlank()) {
                val fallbackResolved = resolveLocalPath(fileName)
                val fallbackFile = File(fallbackResolved)
                if (fallbackFile.exists() && fallbackFile.isFile) {
                    file = fallbackFile
                } else {
                    if (cachedNameIndex == null) {
                        val baseMusic = loadMusicStoragePath()?.takeIf { File(it).exists() } ?: getDefaultMusicDir()
                        val scanned = scanDownloadedTracks(baseMusic)
                        val index = mutableMapOf<String, File>()
                        for (item in scanned) {
                            val real = item.realId ?: item.id.removePrefix("local:")
                            val name = real.substringAfterLast('/').substringAfterLast('\\').lowercase()
                            val path = item.realId?.ifBlank { item.id.removePrefix("local:") } ?: item.id.removePrefix("local:")
                            val mf = File(path)
                            if (mf.exists() && mf.isFile) {
                                if (!index.containsKey(name)) {
                                    index[name] = mf
                                }
                            }
                        }
                        cachedNameIndex = index
                    }
                    val matchedFile = cachedNameIndex[fileName.lowercase()]
                    if (matchedFile != null) {
                        file = matchedFile
                    }
                }
            }
        }

        if (!file.exists() || !file.isFile) {
            println("MusicStorage: ⚠️ Трек плейлиста не найден на диске: '$p'")
            appendLogToFile("MusicStorage: ⚠️ Трек плейлиста не найден на диске: '$p'")
            continue
        }
        val meta = io.github.audiz.util.AudioHeaderParser.extractAudioMetadata(file)
        val rawName = downloadDisplayName(file)
        var artist = meta.artist?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        var title = meta.title?.takeIf { it.isNotBlank() } ?: rawName
        if (meta.title.isNullOrBlank() || meta.artist.isNullOrBlank()) {
            for (delim in delimiters) {
                if (rawName.contains(delim)) {
                    val parts = rawName.split(delim, limit = 2)
                    if (meta.artist.isNullOrBlank()) artist = parts[0].trim()
                    if (meta.title.isNullOrBlank()) title = parts[1].trim()
                    break
                }
            }
        }
        val durationMs = if (meta.durationMs > 0L) meta.durationMs else extractAudioDuration(file)
        val normalizedPath = file.absolutePath.replace('\\', '/')
        val isHQ = normalizedPath.contains("/HQ/", ignoreCase = true) || normalizedPath.endsWith("/HQ", ignoreCase = true)
        val albumQuality = if (isHQ) "Локальный (HQ)" else meta.album?.takeIf { it.isNotBlank() } ?: "Локальный"
        results.add(
            FullTrackInfo(
                id = "local:${file.absolutePath}",
                realId = file.absolutePath,
                title = title,
                available = true,
                durationMs = durationMs,
                artists = listOf(FullArtistInfo(id = 0L, name = artist)),
                albums = listOf(FullAlbumInfo(id = 0L, title = albumQuality, year = null)),
                coverUri = "local:${file.absolutePath}"
            )
        )
    }
    return results
}


/** Удалить аудиофайл трека с диска (и пустую папку артиста, если файлов больше нет) */
actual fun deleteTrackFile(basePath: String, artist: String, trackTitle: String, localFilePath: String?): Boolean {
    try {
        val rawLocal = localFilePath?.trim()
            ?.removePrefix("local:")
            ?.removePrefix("file://")
            ?.removePrefix("file:")
            ?.removeSurrounding("\"")
            ?.removeSurrounding("'")

        val cleanLocal = if (rawLocal != null && rawLocal.startsWith("~/")) {
            System.getProperty("user.home") + rawLocal.substring(1)
        } else if (rawLocal == "~") {
            System.getProperty("user.home")
        } else {
            rawLocal
        }

        if (!cleanLocal.isNullOrBlank()) {
            val resolved = resolveLocalPath(cleanLocal)
            val file = File(resolved)
            if (file.exists() && file.isFile) {
                val parent = file.parentFile
                val deleted = try {
                    java.nio.file.Files.deleteIfExists(file.toPath())
                } catch (e: Exception) {
                    file.delete()
                }
                if (deleted) {
                    println("MusicStorage: Удален локальный файл: ${file.absolutePath}")
                    if (basePath.isNotBlank()) {
                        cleanUpEmptyDir(parent, basePath)
                    }
                    return true
                }
            }

            if (basePath.isNotBlank()) {
                val relFile = File(basePath, cleanLocal)
                if (relFile.exists() && relFile.isFile) {
                    val parent = relFile.parentFile
                    val deleted = try {
                        java.nio.file.Files.deleteIfExists(relFile.toPath())
                    } catch (e: Exception) {
                        relFile.delete()
                    }
                    if (deleted) {
                        println("MusicStorage: Удален относительный файл: ${relFile.absolutePath}")
                        cleanUpEmptyDir(parent, basePath)
                        return true
                    }
                }
            }
        }

        if (basePath.isBlank()) return false

        val cleanArtist = artist.trim()
        val cleanTitle = trackTitle.trim()
        val sanitizedArtist = sanitizeDirName(cleanArtist.ifBlank { "Unknown Artist" })
        val knownExtensions = LOCAL_AUDIO_EXTENSIONS
        val candidateFolders = listOf(File(basePath, "HQ"), File(basePath, "LQ"), File(basePath))

        var wasDeleted = false
        for (folder in candidateFolders) {
            if (!folder.exists()) continue
            val artistDirs = listOfNotNull(
                File(folder, sanitizedArtist),
                if (cleanArtist.isNotBlank()) File(folder, sanitizeKeepSpaces(cleanArtist)) else null,
                if (cleanArtist.isNotBlank()) File(folder, cleanArtist) else null
            ).distinct()

            for (artistDir in artistDirs) {
                if (artistDir.exists() && artistDir.isDirectory) {
                    for (ext in knownExtensions) {
                        val candidateNames = mutableListOf<String>()
                        if (cleanArtist.isNotEmpty()) {
                            candidateNames.add(sanitizeDirName("$cleanArtist — $cleanTitle.$ext"))
                            candidateNames.add(sanitizeDirName("$cleanArtist - $cleanTitle.$ext"))
                            candidateNames.add(sanitizeKeepSpaces("$cleanArtist — $cleanTitle.$ext"))
                            candidateNames.add(sanitizeKeepSpaces("$cleanArtist - $cleanTitle.$ext"))
                            candidateNames.add("$cleanArtist — $cleanTitle.$ext")
                            candidateNames.add("$cleanArtist - $cleanTitle.$ext")
                        }
                        candidateNames.add(sanitizeDirName("$cleanTitle.$ext"))
                        candidateNames.add(sanitizeKeepSpaces("$cleanTitle.$ext"))
                        candidateNames.add("$cleanTitle.$ext")

                        for (name in candidateNames.distinct()) {
                            val fInArtist = File(artistDir, name)
                            if (fInArtist.exists() && fInArtist.isFile) {
                                val deleted = try {
                                    java.nio.file.Files.deleteIfExists(fInArtist.toPath())
                                } catch (e: Exception) {
                                    fInArtist.delete()
                                }
                                if (deleted) {
                                    println("MusicStorage: Удален файл: ${fInArtist.absolutePath}")
                                    wasDeleted = true
                                    cleanUpEmptyDir(artistDir, basePath)
                                }
                            }
                        }
                    }

                    // Дополнительный поиск в папке артиста по частичному имени, если точное совпадение не сработало
                    if (!wasDeleted && cleanTitle.isNotBlank()) {
                        val files = artistDir.listFiles()
                        if (files != null) {
                            for (f in files) {
                                if (!f.isFile) continue
                                val ext = f.extension.lowercase()
                                if (ext !in knownExtensions) continue
                                val nameWithoutExt = f.nameWithoutExtension
                                val matches = nameWithoutExt.equals(cleanTitle, ignoreCase = true) ||
                                    (cleanArtist.isNotBlank() && (
                                        nameWithoutExt.equals("$cleanArtist — $cleanTitle", ignoreCase = true) ||
                                        nameWithoutExt.equals("$cleanArtist - $cleanTitle", ignoreCase = true)
                                    ))
                                if (matches) {
                                    val deleted = try {
                                        java.nio.file.Files.deleteIfExists(f.toPath())
                                    } catch (e: Exception) {
                                        f.delete()
                                    }
                                    if (deleted) {
                                        println("MusicStorage: Удален файл по сопоставлению: ${f.absolutePath}")
                                        wasDeleted = true
                                        cleanUpEmptyDir(artistDir, basePath)
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            }

            for (ext in knownExtensions) {
                val candidateNames = mutableListOf<String>()
                if (cleanArtist.isNotEmpty()) {
                    candidateNames.add(sanitizeDirName("$cleanArtist — $cleanTitle.$ext"))
                    candidateNames.add(sanitizeDirName("$cleanArtist - $cleanTitle.$ext"))
                    candidateNames.add(sanitizeKeepSpaces("$cleanArtist — $cleanTitle.$ext"))
                    candidateNames.add(sanitizeKeepSpaces("$cleanArtist - $cleanTitle.$ext"))
                    candidateNames.add("$cleanArtist — $cleanTitle.$ext")
                    candidateNames.add("$cleanArtist - $cleanTitle.$ext")
                }
                candidateNames.add(sanitizeDirName("$cleanTitle.$ext"))
                candidateNames.add(sanitizeKeepSpaces("$cleanTitle.$ext"))
                candidateNames.add("$cleanTitle.$ext")

                for (name in candidateNames.distinct()) {
                    val fDirect = File(folder, name)
                    if (fDirect.exists() && fDirect.isFile) {
                        val deleted = try {
                            java.nio.file.Files.deleteIfExists(fDirect.toPath())
                        } catch (e: Exception) {
                            fDirect.delete()
                        }
                        if (deleted) {
                            println("MusicStorage: Удален файл: ${fDirect.absolutePath}")
                            wasDeleted = true
                        }
                    }
                }
            }
        }
        return wasDeleted
    } catch (e: Exception) {
        println("MusicStorage: Ошибка при удалении трека '$artist - $trackTitle': ${e.message}")
        return false
    }
}

actual fun clearAllDownloadedMusic(basePath: String): Int {
    if (basePath.isBlank()) return 0
    // A user-selected folder can be a whole existing library. Without an ownership
    // index, bulk removal on Android is safe only within dedicated app directories.
    if (getPlatform().name.startsWith("Android")) {
        val selected = File(basePath).canonicalFile
        check(additionalMusicStorageDirs().any { File(it).canonicalFile == selected }) {
            "Для выбранной папки массовое удаление недоступно. Удаляйте треки по одному."
        }
    }
    var count = 0
    val audioExtensions = LOCAL_AUDIO_EXTENSIONS
    try {
        val folders = listOf(File(basePath, "YamSync"), File(basePath, "HQ"), File(basePath, "LQ"), File(basePath))
        for (folder in folders) {
            if (!folder.exists() || !folder.isDirectory) continue
            // Удаляем аудиофайлы рекурсивно (но не заходя в playlists_cache и playlists!)
            folder.walkBottomUp().forEach { file ->
                if (file.isFile && audioExtensions.contains(file.extension.lowercase())) {
                    if (file.delete()) {
                        count++
                    }
                } else if (file.isDirectory && file != folder && file.name != "playlists_cache" && file.name != "playlists") {
                    if (file.listFiles()?.isEmpty() == true) {
                        file.delete()
                    }
                }
            }
        }
        println("MusicStorage: Удалены все скачанные треки ($count шт.)")
    } catch (e: Exception) {
        println("MusicStorage: Ошибка при удалении скачанной музыки: ${e.message}")
    }
    return count
}

actual fun getLogFilePath(): String {
    val dir = getDefaultMusicDir()
    val file = if (dir.isNotBlank()) File(dir, "yamusic.log") else File("yamusic.log")
    return file.absolutePath
}

actual fun appendLogToFile(line: String) {
    try {
        val file = File(getLogFilePath())
        file.parentFile?.mkdirs()
        file.appendText("$line\n")
    } catch (_: Throwable) {}
}

actual fun listFolderContents(folderPath: String, rootPath: String?): FolderListing {
    val dir = File(folderPath)
    if (!dir.exists() || !dir.isDirectory) {
        return FolderListing(folderPath, null, rootPath, emptyList(), emptyList())
    }

    val supportedExtensions = LOCAL_AUDIO_EXTENSIONS
    val subfolders = mutableListOf<FolderItem>()
    val audioFilePaths = mutableListOf<String>()

    val files = dir.listFiles() ?: emptyArray()
    for (f in files) {
        if (f.name.startsWith(".")) continue
        if (f.isDirectory) {
            val audioCount = try {
                f.walkTopDown().maxDepth(10).count { it.isFile && it.extension.lowercase() in supportedExtensions }
            } catch (_: Exception) { 0 }

            subfolders.add(
                FolderItem(
                    name = f.name,
                    path = f.absolutePath,
                    isDirectory = true,
                    trackCount = audioCount
                )
            )
        } else if (f.isFile && f.extension.lowercase() in supportedExtensions) {
            audioFilePaths.add(f.absolutePath)
        }
    }

    subfolders.sortBy { it.name.lowercase() }
    val tracks = getTracksFromLocalPaths(audioFilePaths).sortedBy { it.title.lowercase() }

    val parent = if (rootPath != null && dir.absolutePath.equals(rootPath, ignoreCase = true)) {
        null
    } else {
        dir.parentFile?.absolutePath
    }

    return FolderListing(
        currentPath = dir.absolutePath,
        parentPath = parent,
        rootPath = rootPath ?: dir.absolutePath,
        subfolders = subfolders,
        tracks = tracks
    )
}

/**
 * Загрузить байты обложки локального аудиофайла (встроенный тег APIC/PICTURE/covr или файл обложки в папке)
 */
actual fun loadLocalCoverBytes(pathOrUri: String): ByteArray? {
    val cleanPath = pathOrUri
        .removePrefix("local:")
        .removePrefix("file://")
        .removePrefix("file:")
    val file = File(cleanPath)
    if (!file.exists()) return null

    val ext = file.extension.lowercase()
    val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
    if (ext in imageExtensions) {
        return try {
            file.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    return io.github.audiz.util.AudioHeaderParser.extractCoverArtBytes(file)
}

/**
 * Получить локальный URL/URI к обложке трека (для MPRIS/системных уведомлений)
 */
actual fun getLocalCoverArtUrl(pathOrUri: String): String? {
    val cleanPath = pathOrUri
        .removePrefix("local:")
        .removePrefix("file://")
        .removePrefix("file:")
    val file = File(cleanPath)
    if (!file.exists()) return null

    val ext = file.extension.lowercase()
    val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
    if (ext in imageExtensions) {
        return "file://${file.absolutePath}"
    }

    val folderCover = io.github.audiz.util.AudioHeaderParser.findFolderCoverFile(file)
    if (folderCover != null && folderCover.exists() && folderCover.length() > 0L) {
        return "file://${folderCover.absolutePath}"
    }

    val bytes = io.github.audiz.util.AudioHeaderParser.extractCoverArtBytes(file) ?: return null
    return try {
        val baseDir = getDefaultMusicDir().ifBlank { System.getProperty("java.io.tmpdir") ?: "." }
        val cacheDir = File(baseDir, ".covers_cache").canonicalFile
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val hash = (file.absolutePath + file.length() + file.lastModified()).hashCode().toUInt().toString(16)
        val cachedFile = File(cacheDir, "cover_$hash.jpg").canonicalFile
        val basePath = cacheDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        if (!cachedFile.canonicalPath.startsWith(basePath)) {
            return null
        }
        if (!cachedFile.exists() || cachedFile.length() == 0L) {
            cachedFile.writeBytes(bytes)
        }
        "file://${cachedFile.absolutePath}"
    } catch (_: Exception) {
        null
    }
}



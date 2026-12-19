@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.audiz

import io.github.audiz.models.EditorialShowcaseData
import io.github.audiz.models.FolderItem
import io.github.audiz.models.WavePersonalCatalog
import io.github.audiz.models.FolderListing
import io.github.audiz.models.FullAlbumInfo
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.PersonalPlaylistItemData
import io.github.audiz.models.LocalPlaylist
import io.github.audiz.models.PlaylistInfo
import io.github.audiz.util.readIosAudioDurationMs
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.AVFoundation.*
import platform.Foundation.*
import platform.posix.memcpy

private const val STORAGE_PATH_KEY = "music_storage_path"

actual fun getDefaultMusicDir(): String {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    val docs = paths.firstOrNull() as? String ?: ""
    return if (docs.isNotEmpty()) "$docs/Music" else docs
}

internal actual fun additionalMusicStorageDirs(): List<String> = emptyList()

actual fun saveMusicStoragePath(path: String) {
    NSUserDefaults.standardUserDefaults.setObject(path, forKey = STORAGE_PATH_KEY)
}

actual fun loadMusicStoragePath(): String? {
    val saved = NSUserDefaults.standardUserDefaults.stringForKey(STORAGE_PATH_KEY)
    if (saved.isNullOrBlank()) return null
    val fileManager = NSFileManager.defaultManager
    if (fileManager.fileExistsAtPath(saved)) return saved

    val currentDocs = (NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).firstOrNull() as? String) ?: ""
    if (currentDocs.isNotBlank() && saved.contains("/Documents/")) {
        val rel = saved.substringAfter("/Documents/")
        val remapped = "$currentDocs/$rel"
        if (fileManager.fileExistsAtPath(remapped)) {
            saveMusicStoragePath(remapped)
            return remapped
        }
    }
    return getDefaultMusicDir()
}

/**
 * 🔄 Разрешить локальный путь на iOS с поддержкой миграции UUID контейнера песочницы.
 * В iOS при каждом обновлении/переустановке приложения меняется <UUID> в
 * /var/mobile/Containers/Data/Application/<UUID>/Documents/...
 * Данная функция динамически сопоставляет сохраненный устаревший путь с актуальной папкой Documents.
 */
@OptIn(BetaInteropApi::class)
fun resolveIosLocalPath(path: String): String {
    val clean = path.trim().removePrefix("local:").removePrefix("file://")
    if (clean.isBlank()) return clean
    val fileManager = NSFileManager.defaultManager
    if (fileManager.fileExistsAtPath(clean)) return clean

    val currentDocs = (NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).firstOrNull() as? String) ?: ""
    val currentMusic = getDefaultMusicDir()

    val docMarker = "/Documents/"
    if (clean.contains(docMarker) && currentDocs.isNotBlank()) {
        val relPath = clean.substringAfter(docMarker)
        val remapped = "$currentDocs/$relPath"
        if (fileManager.fileExistsAtPath(remapped)) {
            return remapped
        }
    }

    val musicMarker = "/Music/"
    if (clean.contains(musicMarker) && currentMusic.isNotBlank()) {
        val relPath = clean.substringAfter(musicMarker)
        val remapped = "$currentMusic/$relPath"
        if (fileManager.fileExistsAtPath(remapped)) {
            return remapped
        }
    }

    return clean
}

actual fun resolveLocalPath(path: String): String = resolveIosLocalPath(path)

internal actual fun writeTextFileAtomic(path: String, text: String): Boolean {
    val dir = path.substringBeforeLast('/', "")
    val fileManager = NSFileManager.defaultManager
    if (dir.isNotEmpty() && !fileManager.fileExistsAtPath(dir)) {
        fileManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    }
    return NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
}

internal actual fun fileLastModifiedMs(path: String): Long? {
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null) ?: return null
    if (attrs[NSFileType] != NSFileTypeRegular) return null
    val modDate = attrs[NSFileModificationDate] as? NSDate ?: return null
    return (modDate.timeIntervalSince1970 * 1000.0).toLong()
}

internal actual fun listFileNames(dirPath: String): List<String> {
    val fileManager = NSFileManager.defaultManager
    val items = fileManager.contentsOfDirectoryAtPath(dirPath, error = null) ?: return emptyList()
    return items.filterIsInstance<String>().filter { name ->
        fileManager.attributesOfItemAtPath("$dirPath/$name", error = null)?.get(NSFileType) == NSFileTypeRegular
    }
}

internal actual fun deleteRegularFile(path: String): Boolean =
    fileLastModifiedMs(path) != null && NSFileManager.defaultManager.removeItemAtPath(path, error = null)

/** Контейнер приложения на iOS может смениться, поэтому плейлисты ищутся и в папке по умолчанию. */
internal actual fun localPlaylistsFallbackDir(): String? = getDefaultMusicDir()

@OptIn(ExperimentalForeignApi::class)
actual fun openTrackFileWriter(basePath: String, artist: String, fileName: String): TrackFileWriter {
    val artistDir = "$basePath/${sanitizeDirName(artist.ifBlank { "Unknown Artist" })}"
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(artistDir)) {
        fileManager.createDirectoryAtPath(artistDir, withIntermediateDirectories = true, attributes = null, error = null)
    }
    val filePath = "$artistDir/${sanitizeKeepSpaces(fileName)}"
    val file = platform.posix.fopen(filePath, "wb") ?: error("Не удалось открыть файл для записи: $filePath")
    return object : TrackFileWriter {
        override fun write(buffer: ByteArray, length: Int) {
            if (length <= 0) return
            val written = buffer.usePinned { pinned ->
                platform.posix.fwrite(pinned.addressOf(0), 1u, length.toULong(), file)
            }
            if (written != length.toULong()) error("Ошибка записи файла: $filePath")
        }
        override fun close() {
            platform.posix.fclose(file)
            io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
            // Исключаем из резервной копии iCloud, как и при обычном сохранении трека
            try {
                NSURL.fileURLWithPath(filePath).setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
            } catch (_: Throwable) {}
        }
        override fun abort() {
            platform.posix.fclose(file)
            platform.posix.remove(filePath)
        }
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun saveTrackFile(basePath: String, artist: String, fileName: String, bytes: ByteArray) {
    val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
    val artistDir = "$basePath/$cleanArtist"
    val fileManager = NSFileManager.defaultManager

    if (!fileManager.fileExistsAtPath(artistDir)) {
        fileManager.createDirectoryAtPath(artistDir, withIntermediateDirectories = true, attributes = null, error = null)
    }

    val cleanFileName = sanitizeKeepSpaces(fileName)
    val filePath = "$artistDir/$cleanFileName"
    bytes.usePinned { pinned ->
        val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        data.writeToFile(filePath, atomically = true)
    }
    io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()

    // Исключаем из резервной копии iCloud, чтобы не заполнять облачный лимит пользователя
    try {
        val url = NSURL.fileURLWithPath(filePath)
        url.setResourceValue(NSNumber(bool = true), forKey = NSURLIsExcludedFromBackupKey, error = null)
    } catch (_: Throwable) {}

    println("iOS Storage: Сохранён файл: $filePath (${bytes.size} байт)")
}

actual fun inspectLocalAudioFile(path: String): LocalAudioFileInfo {
    val resolved = resolveLocalPath(path)
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(resolved)) return LocalAudioFileInfo(resolved, error = "Файл не найден")
    val size = (fileManager.attributesOfItemAtPath(resolved, error = null)?.get(NSFileSize) as? NSNumber)?.longValue ?: 0L
    if (size <= 0L) return LocalAudioFileInfo(resolved, sizeBytes = size, error = "Файл пуст")
    val extension = resolved.substringAfterLast('.', "").lowercase()
    return try {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(resolved), options = null)
        val seconds = CMTimeGetSeconds(asset.duration)
        val durationMs = if (seconds.isFinite() && seconds > 0.0) (seconds * 1000.0).toLong() else 0L
        if (durationMs <= 0L && extension != "aac") {
            LocalAudioFileInfo(resolved, extension.uppercase(), size, error = "Не читается длительность: файл может быть недописан или повреждён")
        } else {
            val bitrate = if (durationMs > 0L && size <= Long.MAX_VALUE / 8L) ((size * 8L) / durationMs).toInt() else null
            LocalAudioFileInfo(resolved, extension.uppercase(), size, durationMs, bitrate)
        }
    } catch (e: Throwable) {
        LocalAudioFileInfo(resolved, extension.uppercase(), size, error = "Ошибка чтения аудио: ${e.message}")
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun canWriteMusicFolder(path: String): Boolean =
    NSFileManager.defaultManager.isWritableFileAtPath(path)

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun saveVerifiedTrackFile(
    basePath: String,
    artist: String,
    fileName: String,
    bytes: ByteArray,
    expectedDurationMs: Long,
): LocalAudioFileInfo {
    val artistDir = "$basePath/${sanitizeDirName(artist.ifBlank { "Unknown Artist" })}"
    val fileManager = NSFileManager.defaultManager
    fileManager.createDirectoryAtPath(artistDir, withIntermediateDirectories = true, attributes = null, error = null)
    val outputPath = "$artistDir/${sanitizeKeepSpaces(fileName)}"
    val partPath = "$artistDir/.${sanitizeKeepSpaces(fileName)}.${NSUUID.UUID().UUIDString}.part"
    try {
        bytes.usePinned { pinned ->
            val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            if (!data.writeToFile(partPath, atomically = true)) error("Не удалось записать временный аудиофайл")
        }
        val inspection = inspectLocalAudioFile(partPath)
        if (!inspection.isValid) error(inspection.error ?: "Аудиофайл не прошёл проверку")
        io.github.audiz.download.audioDurationMismatchError(expectedDurationMs, inspection.durationMs)?.let { error(it) }
        if (fileManager.fileExistsAtPath(outputPath)) fileManager.removeItemAtPath(outputPath, error = null)
        if (!fileManager.moveItemAtPath(partPath, toPath = outputPath, error = null)) error("Не удалось завершить запись аудиофайла")
        io.github.audiz.player.LocalTrackResolver.invalidateAllCaches()
        return inspectLocalAudioFile(outputPath)
    } finally {
        if (fileManager.fileExistsAtPath(partPath)) fileManager.removeItemAtPath(partPath, error = null)
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun saveTrackToFolder(targetDir: String, fileName: String, bytes: ByteArray): String? {
    return try {
        val fileManager = NSFileManager.defaultManager
        if (!fileManager.fileExistsAtPath(targetDir)) {
            fileManager.createDirectoryAtPath(targetDir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        val safeName = sanitizeKeepSpaces(fileName)
        val filePath = "$targetDir/$safeName"
        bytes.usePinned { pinned ->
            val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            data.writeToFile(filePath, atomically = true)
        }
        filePath
    } catch (_: Throwable) {
        null
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun copyFileToFolder(sourceFilePath: String, targetDir: String, destFileName: String?): String? {
    return try {
        val fileManager = NSFileManager.defaultManager
        if (!fileManager.fileExistsAtPath(targetDir)) {
            fileManager.createDirectoryAtPath(targetDir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        val safeName = sanitizeKeepSpaces(destFileName ?: sourceFilePath.substringAfterLast('/'))
        val destPath = "$targetDir/$safeName"
        if (fileManager.fileExistsAtPath(destPath)) {
            fileManager.removeItemAtPath(destPath, error = null)
        }
        fileManager.copyItemAtPath(sourceFilePath, toPath = destPath, error = null)
        destPath
    } catch (_: Throwable) {
        null
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
actual fun saveFileToDirectPath(destFilePath: String, bytes: ByteArray): String? {
    return try {
        val fileManager = NSFileManager.defaultManager
        val parentDir = destFilePath.substringBeforeLast('/')
        if (!fileManager.fileExistsAtPath(parentDir)) {
            fileManager.createDirectoryAtPath(parentDir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        bytes.usePinned { pinned ->
            val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            data.writeToFile(destFilePath, atomically = true)
        }
        destFilePath
    } catch (_: Throwable) {
        null
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun copyFileToDirectPath(sourceFilePath: String, destFilePath: String): String? {
    return try {
        val fileManager = NSFileManager.defaultManager
        val parentDir = destFilePath.substringBeforeLast('/')
        if (!fileManager.fileExistsAtPath(parentDir)) {
            fileManager.createDirectoryAtPath(parentDir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        if (fileManager.fileExistsAtPath(destFilePath)) {
            fileManager.removeItemAtPath(destFilePath, error = null)
        }
        fileManager.copyItemAtPath(sourceFilePath, toPath = destFilePath, error = null)
        destFilePath
    } catch (_: Throwable) {
        null
    }
}

actual fun trackFileExists(basePath: String, artist: String, fileName: String): Boolean {
    val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
    val filePath = "$basePath/$cleanArtist/$fileName"
    val fileManager = NSFileManager.defaultManager
    if (fileManager.fileExistsAtPath(filePath)) return true
    val directPath = "$basePath/$fileName"
    if (fileManager.fileExistsAtPath(directPath)) return true
    val resolved = resolveIosLocalPath(filePath)
    return if (resolved != filePath && resolved.isNotBlank()) {
        fileManager.fileExistsAtPath(resolved)
    } else {
        false
    }
}

actual fun localFileExists(filePath: String): Boolean {
    val clean = filePath.trim().removePrefix("local:").removePrefix("file://")
    if (clean.isBlank()) return false
    val fileManager = NSFileManager.defaultManager
    if (fileManager.fileExistsAtPath(clean)) return true
    val resolved = resolveIosLocalPath(clean)
    return if (resolved != clean && resolved.isNotBlank()) {
        fileManager.fileExistsAtPath(resolved)
    } else {
        false
    }
}

actual fun isDirectory(path: String): Boolean {
    if (path.isBlank()) return false
    val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
    return attrs?.get(NSFileType) == NSFileTypeDirectory
}

actual fun readTextFile(path: String): String? {
    if (path.isBlank()) return null
    return try {
        NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null)
    } catch (_: Throwable) {
        null
    }
}

actual fun scanDownloadedTrackPaths(basePath: String): List<String> {
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(basePath)) {
        return emptyList()
    }
    val supportedExtensions = setOf("m4a", "flac", "mp3", "aac", "opus", "wav", "ogg")
    val result = mutableListOf<String>()
    try {
        val subpaths = fileManager.subpathsOfDirectoryAtPath(basePath, error = null) as? List<String> ?: emptyList()
        for (relPath in subpaths) {
            val ext = relPath.substringAfterLast('.', "").lowercase()
            if (ext in supportedExtensions) {
                result.add("$basePath/$relPath")
            }
        }
    } catch (_: Throwable) {}
    return result
}

actual fun scanDownloadedTracks(basePath: String): List<FullTrackInfo> {
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(basePath)) {
        return emptyList()
    }

    val supportedExtensions = setOf("m4a", "flac", "mp3", "aac", "opus", "wav", "ogg")
    val foundTracks = mutableListOf<FullTrackInfo>()
    val fileModifiedTimes = mutableMapOf<String, Double>()
    val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")

    try {
        val subpaths = fileManager.subpathsOfDirectoryAtPath(basePath, error = null) as? List<String> ?: emptyList()
        for (relPath in subpaths) {
            val ext = relPath.substringAfterLast('.', "").lowercase()
            if (ext !in supportedExtensions) continue

            val fullPath = "$basePath/$relPath"
            val modDate = fileManager.attributesOfItemAtPath(fullPath, error = null)?.get(NSFileModificationDate) as? NSDate
            fileModifiedTimes[fullPath] = modDate?.timeIntervalSince1970 ?: 0.0
            val fileName = relPath.substringAfterLast('/')
            val rawName = fileName.substringBeforeLast('.')

            var artist = ""
            var title = rawName
            for (delim in delimiters) {
                if (rawName.contains(delim)) {
                    val parts = rawName.split(delim, limit = 2)
                    artist = parts[0].trim()
                    title = parts[1].trim()
                    break
                }
            }

            if (artist.isBlank()) {
                val parts = relPath.split('/')
                if (parts.size >= 2) {
                    val parent = parts[parts.size - 2].trim()
                    val ignoreParents = setOf("hq", "lq", "music", "yandexdownloader", "download", "downloads")
                    if (parent.lowercase() !in ignoreParents) {
                        artist = parent
                    } else {
                        artist = "Unknown Artist"
                    }
                } else {
                    artist = "Unknown Artist"
                }
            }

            val isYamSync = fullPath.contains("/YamSync/", ignoreCase = true)
            val isHQ = fullPath.contains("/HQ/", ignoreCase = true) || fullPath.endsWith("/HQ", ignoreCase = true)
            val isLQ = fullPath.contains("/LQ/", ignoreCase = true) || fullPath.endsWith("/LQ", ignoreCase = true)
            val albumQuality = when {
                isYamSync -> "YamSync (P2P)"
                isHQ -> "Скачано (HQ)"
                isLQ -> "Скачано (LQ)"
                else -> "На диске (${ext.uppercase()})"
            }

            val durationMs = readIosAudioDurationMs(fullPath)

            foundTracks.add(
                FullTrackInfo(
                    id = "local:$fullPath",
                    realId = fullPath,
                    title = title,
                    available = true,
                    durationMs = durationMs,
                    artists = listOf(FullArtistInfo(id = 0L, name = artist)),
                    albums = listOf(FullAlbumInfo(id = 0L, title = albumQuality)),
                    coverUri = "local:$fullPath"
                )
            )
        }
    } catch (e: Throwable) {
        println("iOS Storage: Ошибка при сканировании $basePath: ${e.message}")
    }

    // Дедупликация: при наличии и в HQ, и в LQ выбираем версию HQ
    val deduplicated = foundTracks.groupBy { track ->
        val artistKey = track.artists.firstOrNull()?.name?.trim()?.lowercase() ?: ""
        val titleKey = track.title.trim().lowercase()
        artistKey to titleKey
    }.values.map { group ->
        if (group.size == 1) {
            group.first()
        } else {
            group.maxByOrNull { it.albums.firstOrNull()?.title?.contains("HQ") == true } ?: group.first()
        }
    }

    return deduplicated.sortedWith(
        compareByDescending<FullTrackInfo> { fileModifiedTimes[it.realId ?: ""] ?: 0.0 }
            .thenBy { it.artists.firstOrNull()?.name?.trim()?.lowercase() ?: "" }
            .thenBy { it.title.trim().lowercase() }
    )
}

@OptIn(BetaInteropApi::class)
actual fun exportPlaylistToM3u8(basePath: String, playlist: LocalPlaylist, tracks: List<FullTrackInfo>): String {
    if (basePath.isBlank()) return ""
    try {
        val dir = "$basePath/playlists"
        val fileManager = NSFileManager.defaultManager
        if (!fileManager.fileExistsAtPath(dir)) {
            fileManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        val safeName = sanitizeDirName(playlist.title.ifBlank { "Playlist" })
        val filePath = "$dir/$safeName.m3u8"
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
        val nsStr = sb.toString() as NSString
        nsStr.writeToFile(filePath, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        return filePath
    } catch (e: Throwable) {
        println("iOS Storage: Ошибка экспорта M3U8: ${e.message}")
        return ""
    }
}

actual fun getTracksFromLocalPaths(paths: List<String>): List<FullTrackInfo> {
    val fileManager = NSFileManager.defaultManager
    val foundTracks = mutableListOf<FullTrackInfo>()
    val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")
    var cachedNameIndex: Map<String, String>? = null

    for (rawPath in paths) {
        var fullPath = resolveIosLocalPath(rawPath)
        if (!fileManager.fileExistsAtPath(fullPath)) {
            val fileName = rawPath.substringAfterLast('/').substringAfterLast('\\')
            if (fileName.isNotBlank()) {
                val fallbackResolved = resolveIosLocalPath(fileName)
                if (fileManager.fileExistsAtPath(fallbackResolved)) {
                    fullPath = fallbackResolved
                } else {
                    if (cachedNameIndex == null) {
                        val baseMusic = loadMusicStoragePath() ?: getDefaultMusicDir()
                        val scanned = scanDownloadedTracks(baseMusic)
                        val index = mutableMapOf<String, String>()
                        for (item in scanned) {
                            val real = item.realId ?: item.id.removePrefix("local:")
                            val name = real.substringAfterLast('/').substringAfterLast('\\').lowercase()
                            val path = item.realId?.ifBlank { item.id.removePrefix("local:") } ?: item.id.removePrefix("local:")
                            if (fileManager.fileExistsAtPath(path)) {
                                if (!index.containsKey(name)) {
                                    index[name] = path
                                }
                            }
                        }
                        cachedNameIndex = index
                    }
                    val matchedPath = cachedNameIndex[fileName.lowercase()]
                    if (matchedPath != null) {
                        fullPath = matchedPath
                    }
                }
            }
        }

        if (!fileManager.fileExistsAtPath(fullPath)) {
            println("MusicStorage: ⚠️ Трек плейлиста не найден на диске: '$rawPath'")
            appendLogToFile("MusicStorage: ⚠️ Трек плейлиста не найден на диске: '$rawPath'")
            continue
        }
        val fileName = fullPath.substringAfterLast('/')
        val rawName = fileName.substringBeforeLast('.')
        var artist = "Unknown Artist"
        var title = rawName
        for (delim in delimiters) {
            if (rawName.contains(delim)) {
                val parts = rawName.split(delim, limit = 2)
                artist = parts[0].trim()
                title = parts[1].trim()
                break
            }
        }
        val isHQ = fullPath.contains("/HQ/", ignoreCase = true) || fullPath.endsWith("/HQ", ignoreCase = true)
        val albumQuality = if (isHQ) "Локальный (HQ)" else "Локальный"
        val durationMs = readIosAudioDurationMs(fullPath)
        foundTracks.add(
            FullTrackInfo(
                id = "local:$fullPath",
                realId = fullPath,
                title = title,
                available = true,
                durationMs = durationMs,
                artists = listOf(FullArtistInfo(id = 0L, name = artist)),
                albums = listOf(FullAlbumInfo(id = 0L, title = albumQuality, year = null)),
                coverUri = "local:$fullPath"
            )
        )
    }
    return foundTracks
}

actual fun deleteTrackFile(basePath: String, artist: String, trackTitle: String, localFilePath: String?): Boolean {
    val fileManager = NSFileManager.defaultManager
    try {
        val cleanLocal = localFilePath?.trim()
            ?.removePrefix("local:")
            ?.removePrefix("file://")
            ?.removePrefix("file:")
            ?.removeSurrounding("\"")
            ?.removeSurrounding("'")
        if (!cleanLocal.isNullOrBlank()) {
            val resolved = resolveIosLocalPath(cleanLocal)
            if (fileManager.fileExistsAtPath(resolved)) {
                return fileManager.removeItemAtPath(resolved, error = null)
            }
            if (basePath.isNotBlank()) {
                val relPath = "$basePath/$cleanLocal"
                val resolvedRel = resolveIosLocalPath(relPath)
                if (fileManager.fileExistsAtPath(resolvedRel)) {
                    return fileManager.removeItemAtPath(resolvedRel, error = null)
                }
            }
        }

        if (basePath.isBlank()) return false

        val artistDirNames = listOfNotNull(
            sanitizeDirName(artist.ifBlank { "Unknown Artist" }),
            if (artist.isNotBlank()) sanitizeKeepSpaces(artist) else null
        ).distinct()

        for (sub in listOf("YamSync", "HQ", "LQ", "YouTube", "SoundCloud", "")) {
            for (cleanArtist in artistDirNames) {
                val artistDir = if (sub.isNotEmpty()) "$basePath/$sub/$cleanArtist" else "$basePath/$cleanArtist"
                if (!fileManager.fileExistsAtPath(artistDir)) continue

                val items = fileManager.contentsOfDirectoryAtPath(artistDir, error = null) as? List<String> ?: continue
                for (item in items) {
                    if (item.contains(trackTitle, ignoreCase = true)) {
                        val target = "$artistDir/$item"
                        val deleted = fileManager.removeItemAtPath(target, error = null)
                        val remaining = fileManager.contentsOfDirectoryAtPath(artistDir, error = null) as? List<String>
                        if (remaining.isNullOrEmpty()) {
                            fileManager.removeItemAtPath(artistDir, error = null)
                        }
                        if (deleted) return true
                    }
                }
            }
        }
    } catch (e: Throwable) {
        println("iOS Storage: Ошибка при удалении файла: ${e.message}")
    }
    return false
}

actual fun clearAllDownloadedMusic(basePath: String): Int {
    if (basePath.isBlank()) return 0
    val fileManager = NSFileManager.defaultManager
    var count = 0
    val supportedExts = setOf("m4a", "flac", "mp3", "aac", "opus", "wav", "ogg")
    for (sub in listOf("YamSync", "HQ", "LQ", "YouTube", "SoundCloud")) {
        val dir = "$basePath/$sub"
        if (!fileManager.fileExistsAtPath(dir)) continue
        val subpaths = fileManager.subpathsOfDirectoryAtPath(dir, error = null) as? List<String> ?: continue
        for (p in subpaths) {
            val ext = p.substringAfterLast('.', "").lowercase()
            if (ext in supportedExts) {
                count++
            }
        }
        fileManager.removeItemAtPath(dir, error = null)
    }
    return count
}

actual fun getLogFilePath(): String {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    val docs = paths.firstOrNull() as? String ?: ""
    return "$docs/yamusic.log"
}

private val iosLogFileLock = Any()

private fun rotateIosLogFilesIfNeeded(fileManager: NSFileManager, path: String) {
    val sizeNumber = fileManager.attributesOfItemAtPath(path, error = null)?.get(NSFileSize) as? NSNumber ?: return
    if (sizeNumber.longLongValue < LOG_MAX_FILE_BYTES) return
    val oldest = "$path.$LOG_MAX_BACKUPS"
    if (fileManager.fileExistsAtPath(oldest)) {
        fileManager.removeItemAtPath(oldest, error = null)
    }
    for (index in LOG_MAX_BACKUPS - 1 downTo 1) {
        val src = "$path.$index"
        if (fileManager.fileExistsAtPath(src)) {
            fileManager.moveItemAtPath(src, toPath = "$path.${index + 1}", error = null)
        }
    }
    if (!fileManager.moveItemAtPath(path, toPath = "$path.1", error = null)) {
        fileManager.removeItemAtPath(path, error = null)
    }
}

@OptIn(BetaInteropApi::class)
actual fun appendLogToFile(line: String) {
    try {
        synchronized(iosLogFileLock) {
            val path = getLogFilePath()
            val fileManager = NSFileManager.defaultManager
            if (fileManager.fileExistsAtPath(path)) {
                rotateIosLogFilesIfNeeded(fileManager, path)
            }
            if (!fileManager.fileExistsAtPath(path)) {
                fileManager.createFileAtPath(path, contents = null, attributes = null)
            }
            val fileHandle = NSFileHandle.fileHandleForWritingAtPath(path) ?: return
            fileHandle.seekToEndOfFile()
            val nsStr = "$line\n" as NSString
            val data = nsStr.dataUsingEncoding(NSUTF8StringEncoding)
            if (data != null) {
                fileHandle.writeData(data)
            }
            fileHandle.closeFile()
        }
    } catch (_: Throwable) {}
}

actual fun listFolderContents(folderPath: String, rootPath: String?): FolderListing {
    val fileManager = NSFileManager.defaultManager
    val exists = fileManager.fileExistsAtPath(folderPath)
    if (!exists) {
        return FolderListing(folderPath, null, rootPath, emptyList(), emptyList())
    }

    val supportedExtensions = setOf("mp3", "flac", "m4a", "aac", "opus", "wav", "ogg")
    val subfolders = mutableListOf<FolderItem>()
    val audioFilePaths = mutableListOf<String>()

    val items = fileManager.contentsOfDirectoryAtPath(folderPath, null) as? List<*> ?: emptyList<Any>()
    for (item in items) {
        val itemName = item as? String ?: continue
        if (itemName.startsWith(".")) continue
        val fullPath = "$folderPath/$itemName"

        val isDirectoryItem = isDirectory(fullPath)
        if (isDirectoryItem) {
            val audioCount = try {
                scanDownloadedTracks(fullPath).size
            } catch (_: Exception) { 0 }

            subfolders.add(
                FolderItem(
                    name = itemName,
                    path = fullPath,
                    isDirectory = true,
                    trackCount = audioCount
                )
            )
        } else {
            val ext = itemName.substringAfterLast('.', "").lowercase()
            if (ext in supportedExtensions) {
                audioFilePaths.add(fullPath)
            }
        }
    }

    subfolders.sortBy { it.name.lowercase() }
    val tracks = getTracksFromLocalPaths(audioFilePaths).sortedBy { it.title.lowercase() }

    val parent = if (rootPath != null && folderPath.equals(rootPath, ignoreCase = true)) {
        null
    } else {
        folderPath.substringBeforeLast('/', "").ifBlank { null }
    }

    return FolderListing(
        currentPath = folderPath,
        parentPath = parent,
        rootPath = rootPath ?: folderPath,
        subfolders = subfolders,
        tracks = tracks
    )
}

internal fun NSData.toByteArray(): ByteArray {
    val len = this.length.toInt()
    if (len <= 0) return ByteArray(0)
    val bytes = ByteArray(len)
    bytes.usePinned { pinned ->
        memcpy(pinned.addressOf(0), this.bytes, this.length)
    }
    return bytes
}

actual fun loadLocalCoverBytes(pathOrUri: String): ByteArray? {
    val cleanPath = pathOrUri
        .removePrefix("local:")
        .removePrefix("file://")
        .removePrefix("file:")
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(cleanPath)) return null

    val ext = cleanPath.substringAfterLast('.', "").lowercase()
    if (ext in listOf("jpg", "jpeg", "png", "webp", "gif")) {
        val data = NSData.dataWithContentsOfFile(cleanPath) ?: return null
        return data.toByteArray()
    }

    try {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(cleanPath), options = null)
        val metadata = asset.commonMetadata
        for (item in metadata) {
            val metaItem = item as? AVMetadataItem ?: continue
            if (metaItem.commonKey == AVMetadataCommonKeyArtwork) {
                val data = metaItem.dataValue ?: (metaItem.value as? NSData)
                if (data != null) {
                    return data.toByteArray()
                }
            }
        }
    } catch (_: Throwable) {}

    val parentDir = cleanPath.substringBeforeLast('/', "")
    if (parentDir.isNotBlank()) {
        val candidates = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "album.jpg")
        for (cand in candidates) {
            val candPath = "$parentDir/$cand"
            if (fileManager.fileExistsAtPath(candPath)) {
                val data = NSData.dataWithContentsOfFile(candPath)
                if (data != null) return data.toByteArray()
            }
        }
    }

    return null
}

actual fun getLocalCoverArtUrl(pathOrUri: String): String? {
    val cleanPath = pathOrUri
        .removePrefix("local:")
        .removePrefix("file://")
        .removePrefix("file:")
    val fileManager = NSFileManager.defaultManager
    if (!fileManager.fileExistsAtPath(cleanPath)) return null

    val ext = cleanPath.substringAfterLast('.', "").lowercase()
    if (ext in listOf("jpg", "jpeg", "png", "webp", "gif")) {
        return "file://$cleanPath"
    }

    val parentDir = cleanPath.substringBeforeLast('/', "")
    if (parentDir.isNotBlank()) {
        val candidates = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "album.jpg")
        for (cand in candidates) {
            val candPath = "$parentDir/$cand"
            if (fileManager.fileExistsAtPath(candPath)) {
                return "file://$candPath"
            }
        }
    }
    return "file://$cleanPath"
}

// The Android YouTube download engine is not installed on iOS.
internal actual suspend fun writeYoutubeFile(
    path: String, audio: io.github.audiz.fckcensor.YoutubeAudioSource, tags: io.github.audiz.util.AudioTags,
    expectedDurationMs: Long, beforePublish: () -> Unit,
): LocalAudioFileInfo = error("Загрузка YouTube недоступна на этой платформе")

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
import java.io.File
import java.io.RandomAccessFile

internal actual fun writeTextFileAtomic(path: String, text: String): Boolean {
    val target = File(path)
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, ".${target.name}.tmp")
    return try {
        tmp.writeText(text)
        // renameTo атомарен в пределах одного раздела; на Windows он не перезаписывает существующий файл
        tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))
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

actual fun saveTrackFile(basePath: String, artist: String, fileName: String, bytes: ByteArray) {
    val cleanArtist = sanitizeDirName(artist.ifBlank { "Unknown Artist" })
    val artistDir = File(basePath, cleanArtist)

    if (!artistDir.exists()) {
        artistDir.mkdirs()
    }

    val outputFile = File(artistDir, sanitizeKeepSpaces(fileName))
    outputFile.writeBytes(bytes)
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
        candidateDirs.add(File(baseDir, "YouTube"))
        candidateDirs.add(File(baseDir, "SoundCloud"))

        if (!parentName.isNullOrBlank() && parentName != "HQ" && parentName != "LQ" && parentName != "YouTube" && parentName != "SoundCloud" && parentName != "YamSync") {
            candidateDirs.add(File(baseDir, parentName))
            candidateDirs.add(File(baseDir, "YamSync/$parentName"))
            candidateDirs.add(File(baseDir, "HQ/$parentName"))
            candidateDirs.add(File(baseDir, "LQ/$parentName"))
            candidateDirs.add(File(baseDir, "YouTube/$parentName"))
            candidateDirs.add(File(baseDir, "SoundCloud/$parentName"))
            val sanitizedParent = sanitizeDirName(parentName)
            if (sanitizedParent != parentName) {
                candidateDirs.add(File(baseDir, sanitizedParent))
                candidateDirs.add(File(baseDir, "YamSync/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "HQ/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "LQ/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "YouTube/$sanitizedParent"))
                candidateDirs.add(File(baseDir, "SoundCloud/$sanitizedParent"))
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
                    candidateDirs.add(File(baseDir, "YouTube/$potentialArtist"))
                    candidateDirs.add(File(baseDir, "SoundCloud/$potentialArtist"))
                    val sanArtist = sanitizeDirName(potentialArtist)
                    if (sanArtist != potentialArtist) {
                        candidateDirs.add(File(baseDir, sanArtist))
                        candidateDirs.add(File(baseDir, "YamSync/$sanArtist"))
                        candidateDirs.add(File(baseDir, "HQ/$sanArtist"))
                        candidateDirs.add(File(baseDir, "LQ/$sanArtist"))
                        candidateDirs.add(File(baseDir, "YouTube/$sanArtist"))
                        candidateDirs.add(File(baseDir, "SoundCloud/$sanArtist"))
                    }
                }
                break
            }
        }

        val extList = listOf(".m4a", ".mp3", ".flac", ".aac", ".opus", ".wav", ".ogg")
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

actual fun scanDownloadedTrackPaths(basePath: String): List<String> {
    val rootDir = File(basePath)
    if (!rootDir.exists() || !rootDir.isDirectory) return emptyList()
    val supportedExtensions = setOf("m4a", "flac", "mp3", "aac", "opus", "wav", "ogg")
    return try {
        rootDir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in supportedExtensions }
            .map { it.absolutePath.replace('\\', '/') }
            .toList()
    } catch (_: Throwable) {
        emptyList()
    }
}

actual fun scanDownloadedTracks(basePath: String): List<FullTrackInfo> {
    val rootDir = File(basePath)
    if (!rootDir.exists() || !rootDir.isDirectory) {
        return emptyList()
    }

    val supportedExtensions = setOf("m4a", "flac", "mp3", "aac", "opus", "wav", "ogg")
    val foundTracks = mutableListOf<FullTrackInfo>()
    val delimiters = listOf(" — ", " – ", " - ", "_—_", "_-_", "-")

    val fileLengths = mutableMapOf<String, Long>()
    val fileModifiedTimes = mutableMapOf<String, Long>()

    try {
        val audioFiles = rootDir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in supportedExtensions }
            .toList()

        for (file in audioFiles) {
            fileLengths[file.absolutePath] = file.length()
            fileModifiedTimes[file.absolutePath] = file.lastModified()
            val meta = io.github.audiz.util.AudioHeaderParser.extractAudioMetadata(file)
            val rawName = file.nameWithoutExtension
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
                val ignoreParents = setOf("hq", "lq", "yamsync", "music", "yandexdownloader", "download", "downloads", rootDir.name.lowercase())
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
                    albums = listOf(FullAlbumInfo(id = 0L, title = albumQuality)),
                    coverUri = "local:${file.absolutePath}"
                )
            )
        }
    } catch (e: Exception) {
        AppLogger.e("MusicStorage", "Ошибка при сканировании $basePath: ${e.message}", e)
    }

    // Дедупликация: если один и тот же трек есть и в HQ, и в LQ — выбираем версию HQ (или с большим размером)
    val deduplicated = foundTracks.groupBy { track ->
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
        val rawName = file.nameWithoutExtension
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
        val knownExtensions = listOf("flac", "m4a", "aac", "mp3", "opus", "wav", "ogg")
        val candidateFolders = listOf(
            File(basePath, "HQ"),
            File(basePath, "LQ"),
            File(basePath, "YouTube"),
            File(basePath, "SoundCloud"),
            File(basePath, "YamSync"),
            File(basePath),
        )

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
    var count = 0
    val audioExtensions = setOf("flac", "m4a", "aac", "mp3", "opus", "wav", "ogg")
    try {
        val folders = listOf(File(basePath, "YamSync"), File(basePath, "HQ"), File(basePath, "LQ"), File(basePath, "YouTube"), File(basePath, "SoundCloud"), File(basePath))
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

private val logFileLock = Any()

private fun rotateLogFilesIfNeeded(file: File) {
    if (!file.exists() || file.length() < LOG_MAX_FILE_BYTES) return
    val parent = file.parentFile ?: return
    val oldest = File(parent, "${file.name}.$LOG_MAX_BACKUPS")
    if (oldest.exists()) oldest.delete()
    for (index in LOG_MAX_BACKUPS - 1 downTo 1) {
        val src = File(parent, "${file.name}.$index")
        if (src.exists()) {
            src.renameTo(File(parent, "${file.name}.${index + 1}"))
        }
    }
    val firstBackup = File(parent, "${file.name}.1")
    if (!file.renameTo(firstBackup)) {
        file.writeText("")
    }
}

actual fun appendLogToFile(line: String) {
    try {
        kotlin.synchronized(logFileLock) {
            val file = File(getLogFilePath())
            file.parentFile?.mkdirs()
            rotateLogFilesIfNeeded(file)
            file.appendText("$line\n")
        }
    } catch (_: Throwable) {}
}

actual fun listFolderContents(folderPath: String, rootPath: String?): FolderListing {
    val dir = File(folderPath)
    if (!dir.exists() || !dir.isDirectory) {
        return FolderListing(folderPath, null, rootPath, emptyList(), emptyList())
    }

    val supportedExtensions = setOf("mp3", "flac", "m4a", "aac", "opus", "wav", "ogg")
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



package io.github.audiz

/**
 * 🔥 КРОСС-ПЛАТФОРМЕННЫЕ КОНТРАКТЫ ДЛЯ ХРАНЕНИЯ МУЗЫКИ
 * Организованная структура: {basePath}/{Artist}/{Artist — Title.ext}
 */

expect fun getDefaultMusicDir(): String

/** Старые/резервные папки приложения, которые нужно сохранить в локальной библиотеке. */
internal expect fun additionalMusicStorageDirs(): List<String>

expect fun saveTrackFile(basePath: String, artist: String, fileName: String, bytes: ByteArray)

/** Проверенные свойства локального аудио. Битрейт здесь — оценка по размеру и длительности, а не паспорт исходного кодека. */
data class LocalAudioFileInfo(
    val path: String,
    val format: String = "",
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
    val estimatedBitrateKbps: Int? = null,
    val error: String? = null,
) {
    val isValid: Boolean get() = error == null
}

/** Прочитать сигнатуру, размер и длительность без загрузки всего файла в память. */
expect fun inspectLocalAudioFile(path: String): LocalAudioFileInfo

/** Записать через .part и опубликовать конечный файл только после проверки аудиоконтейнера и длительности. */
expect fun saveVerifiedTrackFile(
    basePath: String, artist: String, fileName: String, bytes: ByteArray, expectedDurationMs: Long = 0L,
): LocalAudioFileInfo

internal expect suspend fun writeYoutubeFile(
    path: String, audio: io.github.audiz.fckcensor.YoutubeAudioSource, tags: io.github.audiz.util.AudioTags,
    expectedDurationMs: Long, beforePublish: () -> Unit,
): LocalAudioFileInfo

expect fun canWriteMusicFolder(path: String): Boolean

/** Файл трека, открытый для последовательной записи кусками (без загрузки целиком в память). */
interface TrackFileWriter {
    fun write(buffer: ByteArray, length: Int)
    /** Закрыть файл после успешной записи. */
    fun close()
    /** Закрыть и удалить недописанный файл. */
    fun abort()
}

/** Открыть файл трека для потоковой записи: {basePath}/{Artist}/{fileName} */
expect fun openTrackFileWriter(basePath: String, artist: String, fileName: String): TrackFileWriter

expect fun saveTrackToFolder(targetDir: String, fileName: String, bytes: ByteArray): String?

expect fun copyFileToFolder(sourceFilePath: String, targetDir: String, destFileName: String? = null): String?

expect fun saveFileToDirectPath(destFilePath: String, bytes: ByteArray): String?

expect fun copyFileToDirectPath(sourceFilePath: String, destFilePath: String): String?

expect fun trackFileExists(basePath: String, artist: String, fileName: String): Boolean

expect fun saveMusicStoragePath(path: String)
expect fun loadMusicStoragePath(): String?

expect fun localFileExists(filePath: String): Boolean

/** Разрешить локальный путь к файлу с fallback поиском / сопоставлением путей */
expect fun resolveLocalPath(path: String): String

expect fun isDirectory(path: String): Boolean

expect fun readTextFile(path: String): String?

expect fun scanDownloadedTracks(basePath: String): List<io.github.audiz.models.FullTrackInfo>

/** Быстро получить список всех существующих путей к скачанным аудиофайлам (без чтения метаданных и длительности) */
expect fun scanDownloadedTrackPaths(basePath: String): List<String>

/**
 * Примитивы файлового ввода-вывода для общего кода (кеши, локальные плейлисты).
 * Сериализация и раскладка файлов живут в [PlaylistCacheStorage.kt], здесь — только платформенная запись/чтение.
 */

/** Записать текст в файл атомарно (через временный файл), создав родительские папки. */
internal expect fun writeTextFileAtomic(path: String, text: String): Boolean

/** Время последнего изменения файла в миллисекундах с эпохи или null, если файла нет. */
internal expect fun fileLastModifiedMs(path: String): Long?

/** Имена обычных файлов (без подпапок) в директории; пустой список, если директории нет. */
internal expect fun listFileNames(dirPath: String): List<String>

internal expect fun deleteRegularFile(path: String): Boolean

/** Резервная папка для поиска локальных плейлистов, если основная недоступна (например, сменился контейнер приложения). */
internal expect fun localPlaylistsFallbackDir(): String?

/** Экспортировать локальный плейлист в формат M3U8: {basePath}/playlists/{title}.m3u8 */
expect fun exportPlaylistToM3u8(basePath: String, playlist: io.github.audiz.models.LocalPlaylist, tracks: List<io.github.audiz.models.FullTrackInfo>): String

expect fun getTracksFromLocalPaths(paths: List<String>): List<io.github.audiz.models.FullTrackInfo>

/** Удалить аудиофайл трека с диска (и пустую папку артиста, если файлов больше нет) */
expect fun deleteTrackFile(basePath: String, artist: String, trackTitle: String, localFilePath: String? = null): Boolean

/** Удалить скачанные треки из каталога загрузок */
expect fun clearAllDownloadedMusic(basePath: String): Int

internal const val LOG_MAX_FILE_BYTES: Long = 5L * 1024 * 1024
internal const val LOG_MAX_BACKUPS: Int = 3

expect fun appendLogToFile(line: String)

expect fun getLogFilePath(): String

private val ILLEGAL_CHARS_REGEX = Regex("[\\\\/:*?\"<>|]")

fun sanitizeKeepSpaces(input: String): String {
    return input.replace(ILLEGAL_CHARS_REGEX, "_")
}

fun sanitizeDirName(name: String): String {
    return name.replace(ILLEGAL_CHARS_REGEX, "_").trim().ifEmpty { "Unknown" }
}

expect fun listFolderContents(folderPath: String, rootPath: String? = null): io.github.audiz.models.FolderListing

/** Загрузить байты обложки локального аудиофайла (встроенный тег APIC/PICTURE/covr или файл обложки в папке) */
expect fun loadLocalCoverBytes(pathOrUri: String): ByteArray?

/** Получить локальный URL/URI к обложке трека (для MPRIS/системных уведомлений) */
expect fun getLocalCoverArtUrl(pathOrUri: String): String?

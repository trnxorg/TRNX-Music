package io.github.audiz

import android.os.Environment
import java.io.File
import java.io.FileOutputStream

private const val APP_MUSIC_FOLDER = "TRNX Music"

internal fun publicMusicDir(): File =
    File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), APP_MUSIC_FOLDER)

private fun appExternalMusicDir(): File? = runCatching {
    AppContextHolder.appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        ?.let { File(it, APP_MUSIC_FOLDER) }
}.getOrNull()

private fun appInternalMusicDir(): File? = runCatching {
    File(AppContextHolder.appContext.filesDir, "Music/$APP_MUSIC_FOLDER")
}.getOrNull()

/** canWrite() на Android/FUSE не гарантирует open(): проверяем именно создание
 *  небольшого аудиофайла и сразу удаляем только созданный нами probe. */
private fun canCreateAudioFile(dir: File): Boolean =
    (dir.isDirectory || dir.mkdirs()) && canWriteMusicFolder(dir.absolutePath)

actual fun getDefaultMusicDir(): String {
    val public = publicMusicDir()
    if (canCreateAudioFile(public)) return public.absolutePath
    // Общая Music может запрещать File API при scoped storage. Папки самого
    // приложения доступны без MANAGE_EXTERNAL_STORAGE и без новых разрешений.
    val appExternal = appExternalMusicDir()
    if (appExternal != null && canCreateAudioFile(appExternal)) return appExternal.absolutePath
    val appInternal = appInternalMusicDir()
    if (appInternal != null && canCreateAudioFile(appInternal)) return appInternal.absolutePath
    return appExternal?.absolutePath ?: appInternal?.absolutePath ?: public.absolutePath
}

internal actual fun additionalMusicStorageDirs(): List<String> =
    listOfNotNull(publicMusicDir(), appExternalMusicDir(), appInternalMusicDir())
        // App-specific Music/TRNX Music изначально может не существовать.
        // Старый filter молча выбрасывал оба рабочих fallback до первой записи,
        // поэтому EPERM в общей Music повторялся в той же общей Music.
        .onEach { dir -> if (!dir.exists()) runCatching { dir.mkdirs() } }
        .filter { it.isDirectory }
        .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        .map { it.absolutePath }

actual fun saveMusicStoragePath(path: String) {
    AppContextHolder.saveStoragePath(path)
}

actual fun loadMusicStoragePath(): String? {
    return AppContextHolder.loadStoragePath()
}

internal actual fun notifyMusicScanner(path: String) {
    runCatching {
        android.media.MediaScannerConnection.scanFile(AppContextHolder.appContext, arrayOf(path), null, null)
    }.onFailure { io.github.audiz.util.AppLogger.w("MusicStorage", "Не удалось обновить медиатеку Android") }
}

package io.github.audiz.torrent

import io.github.audiz.temporaryAudioFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private suspend fun digest(source: InputStream, copy: OutputStream? = null): ByteArray {
    val sha = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = source.read(buffer)
        if (n < 0) break
        sha.update(buffer, 0, n)
        copy?.write(buffer, 0, n)
    }
    return sha.digest()
}

/** Publish a verified file without changing an unrelated file of the same name. */
internal suspend fun publishTorrentAudio(source: File, library: File, entry: TorrentAudioFile) {
    require(entry.isSelectable() && source.isFile && source.length() == entry.size)
    val root = File(library.canonicalFile, "Torrent")
    val target = File(root, entry.path)
    require(target.canonicalFile == target.absoluteFile) { "В пути есть символическая ссылка" }
    val parent = checkNotNull(target.parentFile)
    check(parent.isDirectory || parent.mkdirs()) { "Нет доступа к папке загрузки" }
    if (target.exists()) {
        check(target.isFile && target.length() == entry.size &&
            source.inputStream().use { digest(it) }.contentEquals(target.inputStream().use { digest(it) })
        ) { "Другой файл с этим именем уже существует" }
        return
    }
    // MediaProvider checks the last extension even for temporary files under Music.
    val pending = temporaryAudioFile(File(parent, "yam-download." + target.extension))
    check(pending.createNewFile()) { "Не удалось создать временный аудиофайл" }
    try {
        val expected = source.inputStream().use { input ->
            pending.outputStream().use { output -> digest(input, output) }
        }
        check(pending.length() == entry.size && expected.contentEquals(pending.inputStream().use { digest(it) })) {
            "Не прошла проверка записи на карту"
        }
        currentCoroutineContext().ensureActive()
        check(!target.exists() && pending.renameTo(target)) { "Не удалось опубликовать файл" }
    } finally {
        if (pending.exists()) pending.delete()
    }
}

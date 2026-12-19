package io.github.audiz

import android.content.ClipData
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

actual fun shareTrackFile(
    filePath: String,
    title: String,
    artist: String,
    trackId: String,
    albumId: Long?
) {
    val context = try { AppContextHolder.appContext } catch (_: Throwable) { return }
    val file = File(filePath)
    val caption = buildTrackShareCaption(title, artist, trackId)

    try {
        if (file.exists()) {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, caption)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            val chooser = Intent.createChooser(shareIntent, "Поделиться треком в мессенджер").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } else {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, caption)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(shareIntent, "Поделиться треком в мессенджер").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
    } catch (e: Exception) {
        AppLogger.e("PlatformShare", "Ошибка при отправке трека: ${e.message}")
    }
}

actual suspend fun shareTextAsFile(
    fileName: String,
    content: String,
    chooserTitle: String
): Boolean {
    val context = try { AppContextHolder.appContext } catch (_: Throwable) { return false }
    val safeName = sanitizeShareFileName(fileName)
    return try {
        val file = withContext(Dispatchers.IO) {
            File(context.cacheDir, safeName).apply {
                writeText(content, Charsets.UTF_8)
            }
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, safeName)
            clipData = ClipData.newRawUri(safeName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        withContext(Dispatchers.Main) {
            context.startActivity(chooser)
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AppLogger.e("PlatformShare", "Ошибка при отправке файла $safeName: ${e.message}", e)
        false
    }
}

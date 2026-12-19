@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.audiz

import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.*
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

actual fun shareTrackFile(
    filePath: String,
    title: String,
    artist: String,
    trackId: String,
    albumId: Long?
) {
    val caption = buildTrackShareCaption(title, artist, trackId)

    try {
        UIPasteboard.generalPasteboard.string = caption
    } catch (_: Throwable) {}

    try {
        val items = mutableListOf<Any>()
        val fileManager = NSFileManager.defaultManager
        if (filePath.isNotBlank() && fileManager.fileExistsAtPath(filePath)) {
            items.add(NSURL.fileURLWithPath(filePath))
        }
        items.add(caption)

        val rootVC = findTopViewController()

        if (rootVC != null) {
            val activityVC = UIActivityViewController(activityItems = items, applicationActivities = null)
            activityVC.popoverPresentationController?.sourceView = rootVC.view
            activityVC.popoverPresentationController?.sourceRect = rootVC.view.bounds
            rootVC.presentViewController(activityVC, animated = true, completion = null)
        }
    } catch (e: Throwable) {
        AppLogger.e("PlatformShare", "Ошибка вызова UIActivityViewController: ${e.message}", e)
    }
}

actual suspend fun shareTextAsFile(
    fileName: String,
    content: String,
    chooserTitle: String
): Boolean {
    val safeName = sanitizeShareFileName(fileName)
    return try {
        val tempPath = withContext(DispatcherIO) {
            val path = "${NSTemporaryDirectory().trimEnd('/')}/$safeName"
            val written = NSString.create(string = content)
                .writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
            if (written) path else null
        } ?: return false

        withContext(Dispatchers.Main) {
            val topVC = findTopViewController() ?: return@withContext false
            val fileUrl = NSURL.fileURLWithPath(tempPath)
            val activityVC = UIActivityViewController(
                activityItems = listOf(fileUrl),
                applicationActivities = null
            )
            activityVC.popoverPresentationController?.sourceView = topVC.view
            activityVC.popoverPresentationController?.sourceRect = topVC.view.bounds
            topVC.presentViewController(activityVC, animated = true, completion = null)
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        AppLogger.e("PlatformShare", "Ошибка при отправке файла $safeName: ${e.message}", e)
        false
    }
}

private fun findTopViewController(): UIViewController? {
    val window = UIApplication.sharedApplication.keyWindow
        ?: (UIApplication.sharedApplication.windows.firstOrNull() as? UIWindow)
    var top = window?.rootViewController ?: return null
    while (top.presentedViewController != null) {
        top = top.presentedViewController!!
    }
    return top
}

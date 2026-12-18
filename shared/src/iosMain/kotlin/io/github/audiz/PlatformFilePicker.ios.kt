package io.github.audiz

import androidx.compose.runtime.Composable
import platform.Foundation.*
import platform.UIKit.*
import platform.darwin.NSObject

actual val isPlatformPickerSupported: Boolean = true

actual fun pickDirectory(): String? {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    return paths.firstOrNull() as? String
}

actual fun pickAudioOrPlaylistFile(): String? = null
 
actual fun pickSaveFile(defaultFileName: String, title: String): String? {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    val docs = paths.firstOrNull() as? String ?: return null
    return "$docs/$defaultFileName"
}

@Suppress("CONFLICTING_OVERLOADS")
private class IosDocPickerDelegate(
    private val onResult: (String?) -> Unit
) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
        val path = url?.path
        onResult(path)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        onResult(null)
    }
}

private var activePickerDelegate: IosDocPickerDelegate? = null

actual fun launchDirectoryPicker(onResult: (String?) -> Unit) {
    val keyWindow = UIApplication.sharedApplication.keyWindow 
        ?: UIApplication.sharedApplication.windows.firstOrNull() as? UIWindow
    val rootVc = keyWindow?.rootViewController
    if (rootVc == null) {
        val docs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).firstOrNull() as? String
        onResult(docs)
        return
    }

    try {
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.folder", "public.directory"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeOpen
        )
        val delegate = IosDocPickerDelegate { path ->
            activePickerDelegate = null
            onResult(path)
        }
        activePickerDelegate = delegate
        picker.delegate = delegate
        rootVc.presentViewController(picker, animated = true, completion = null)
    } catch (_: Throwable) {
        val docs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).firstOrNull() as? String
        onResult(docs)
    }
}

actual fun launchAudioOrPlaylistFilePicker(onResult: (String?) -> Unit) {
    val keyWindow = UIApplication.sharedApplication.keyWindow 
        ?: UIApplication.sharedApplication.windows.firstOrNull() as? UIWindow
    val rootVc = keyWindow?.rootViewController
    if (rootVc == null) {
        onResult(null)
        return
    }

    try {
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.audio", "public.mp3", "com.apple.m4a-audio", "public.playlist"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeOpen
        )
        val delegate = IosDocPickerDelegate { path ->
            activePickerDelegate = null
            onResult(path)
        }
        activePickerDelegate = delegate
        picker.delegate = delegate
        rootVc.presentViewController(picker, animated = true, completion = null)
    } catch (_: Throwable) {
        onResult(null)
    }
}

@Composable
internal actual fun rememberWallpaperPicker(onResult: (String) -> Unit, onUnavailable: () -> Unit): () -> Unit =
    { launchWallpaperPicker(onResult, onUnavailable) }

private fun launchWallpaperPicker(onResult: (String) -> Unit, onUnavailable: () -> Unit) {
    val window = UIApplication.sharedApplication.keyWindow
        ?: UIApplication.sharedApplication.windows.firstOrNull() as? UIWindow
    var presenter = window?.rootViewController
    while (true) presenter = presenter?.presentedViewController ?: break
    if (presenter == null) return onUnavailable()

    val picker = UIDocumentPickerViewController(
        documentTypes = listOf("public.image"),
        inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
    )
    val delegate = IosDocPickerDelegate { path ->
        activePickerDelegate = null
        path?.let(onResult)
    }
    activePickerDelegate = delegate
    picker.delegate = delegate
    presenter.presentViewController(picker, animated = true, completion = null)
}

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@Composable
internal actual fun rememberTextFilePicker(
    title: String,
    onResult: (String) -> Unit,
    onError: (String) -> Unit,
): () -> Unit = {
    val window = UIApplication.sharedApplication.keyWindow
        ?: UIApplication.sharedApplication.windows.firstOrNull() as? UIWindow
    var presenter = window?.rootViewController
    while (true) presenter = presenter?.presentedViewController ?: break
    if (presenter == null) {
        onError("Не удалось открыть выбор файла")
    } else {
        val picker = UIDocumentPickerViewController(
            documentTypes = listOf("public.plain-text", "public.text", "public.data"),
            inMode = UIDocumentPickerMode.UIDocumentPickerModeImport,
        )
        val delegate = IosDocPickerDelegate { path ->
            activePickerDelegate = null
            if (path == null) return@IosDocPickerDelegate
            val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
            val size = (attrs?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
            if (size > MAX_TEXT_PICK_BYTES) {
                onError("Файл слишком большой (максимум 2 МБ)")
                return@IosDocPickerDelegate
            }
            val text = NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null)
            if (text == null) {
                onError("Не удалось прочитать файл")
            } else {
                onResult(text)
            }
        }
        activePickerDelegate = delegate
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

actual fun getPlatformPresetDirectories(): List<Pair<String, String>> {
    val paths = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true)
    val docs = paths.firstOrNull() as? String ?: return emptyList()
    val fileManager = NSFileManager.defaultManager
    val list = mutableListOf<Pair<String, String>>()
    list.add("📁 Папка Документы" to docs)
    val yamSync = "$docs/YamSync"
    if (fileManager.fileExistsAtPath(yamSync)) {
        list.add("⚡ YamSync" to yamSync)
    }
    val hq = "$docs/HQ"
    if (fileManager.fileExistsAtPath(hq)) {
        list.add("🎧 Папка HQ" to hq)
    }
    return list
}

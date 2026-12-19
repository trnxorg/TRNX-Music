package io.github.audiz

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.util.AtomicFile
import io.github.audiz.util.AppLogger
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

object AppContextHolder {
    lateinit var appContext: Context

    private const val PREFS_NAME = "MusicDownloaderPrefs"
    private const val SESSION_KEY = "session_cookie"
    private const val STORAGE_PATH_KEY = "music_storage_path"

    private val prefs: SharedPreferences
        get() = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // SharedPreferences читает весь XML при первом обращении к любой настройке.
    // Большие каталоги держим отдельно, чтобы они не блокировали холодный старт.
    private val fileBackedConfigKeys = setOf(
        AppConfigKeys.YTM_RESOLVE_CACHE,
        AppConfigKeys.FCK_LIST_CACHE,
        AppConfigKeys.YM_LIBERTY_LIST_CACHE,
    )
    private val fileConfigLock = Any()

    private fun configFile(key: String): AtomicFile =
        AtomicFile(File(File(appContext.filesDir, "large_config"), "$key.json"))

    private fun readConfigFile(key: String): String? {
        return try {
            configFile(key).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeConfigFile(key: String, value: String): Boolean {
        val target = configFile(key)
        var output: java.io.FileOutputStream? = null
        return try {
            target.baseFile.parentFile?.mkdirs()
            val stream = target.startWrite()
            output = stream
            stream.write(value.toByteArray(Charsets.UTF_8))
            target.finishWrite(stream)
            true
        } catch (_: Exception) {
            if (output != null) target.failWrite(output)
            false
        }
    }

    /** Одноразовая миграция в фоне; старое значение удаляется только после записи копии. */
    fun migrateLargeConfigCaches() {
        synchronized(fileConfigLock) {
            for (key in fileBackedConfigKeys) {
                val legacy = prefs.getString(key, null) ?: continue
                if (writeConfigFile(key, legacy)) {
                    prefs.edit().remove(key).apply()
                }
            }
        }
    }

    fun saveToken(token: String) {
        prefs.edit().putString(SESSION_KEY, token).apply()
    }

    fun loadToken(): String? {
        return prefs.getString(SESSION_KEY, null)
    }

    fun saveStoragePath(path: String) {
        prefs.edit().putString(STORAGE_PATH_KEY, path).apply()
    }

    fun loadStoragePath(): String? {
        return prefs.getString(STORAGE_PATH_KEY, null)
    }

    fun saveConfig(key: String, value: String) {
        if (key in fileBackedConfigKeys) {
            synchronized(fileConfigLock) {
                // При неудачной записи сохраняем прежний путь, данные не теряются.
                if (writeConfigFile(key, value)) {
                    prefs.edit().remove(key).apply()
                } else {
                    prefs.edit().putString(key, value).apply()
                }
            }
        } else {
            prefs.edit().putString(key, value).apply()
        }
    }

    fun loadConfig(key: String): String? {
        if (key in fileBackedConfigKeys) {
            synchronized(fileConfigLock) {
                // Fallback нужен на время первой миграции и при сбое файла.
                readConfigFile(key)?.let { return it }
            }
        }
        return prefs.getString(key, null)
    }
}

class AndroidPlatform : Platform {
    override val name: String = "Android ${android.os.Build.VERSION.SDK_INT}"
    override val isMobile: Boolean = true
}

actual fun getPlatform(): Platform = AndroidPlatform()

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual val DispatcherIO: CoroutineDispatcher = Dispatchers.IO

actual inline fun <R> synchronized(lock: Any, block: () -> R): R = kotlin.synchronized(lock, block)

actual fun getLocalIpAddress(): String {
    try {
        val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (iface.isLoopback || !iface.isUp) continue
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val addr = addresses.nextElement()
                if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                    val host = addr.hostAddress ?: ""
                    if (host.isNotBlank()) return host
                }
            }
        }
    } catch (_: Exception) {}
    return "127.0.0.1"
}

actual fun getDeviceName(): String {
    val model = android.os.Build.MODEL
    val manufacturer = android.os.Build.MANUFACTURER
    return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
}

actual fun generateRandomSessionToken(): String =
    java.util.UUID.randomUUID().toString().replace("-", "").take(10).lowercase()




actual fun saveFilePlatformSpecific(bytes: ByteArray, fileName: String) {
    try {
        val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val outputFile = File(downloadDir, fileName)

        outputFile.writeBytes(bytes)
        AppLogger.i("Platform", "Android IO: Файл успешно сохранен в загрузки: ${outputFile.absolutePath}")
    } catch (e: Exception) {
        AppLogger.e("AndroidIO", "Ошибка сохранения файла: ${e.message}")
    }
}

actual fun saveSessionToken(token: String) {
    AppContextHolder.saveToken(token)
}

actual fun loadSavedSessionToken(): String? {
    return AppContextHolder.loadToken()
}

actual fun saveAppConfig(key: String, value: String) {
    AppContextHolder.saveConfig(key, value)
}

actual fun loadAppConfig(key: String): String? {
    return AppContextHolder.loadConfig(key)
}

actual fun getFileSize(filePath: String): Long {
    val file = File(filePath)
    return if (file.exists()) file.length() else 0L
}

actual fun localTimezoneOffsetMs(): Long =
    java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()

package io.github.audiz.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import io.github.audiz.AndroidFilePickerBridge
import io.github.audiz.App
import io.github.audiz.AppContextHolder
import io.github.audiz.DeepLinkHandler
import io.github.audiz.MediaPlaybackBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var pendingDirectoryCallback: ((String?) -> Unit)? = null
    private var pendingFileCallback: ((String?) -> Unit)? = null

    private val openDocumentTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val path = uri?.let { AndroidFilePickerBridge.resolveTreeUriToPath(applicationContext, it) }
        pendingDirectoryCallback?.invoke(path)
        pendingDirectoryCallback = null
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val path = uri?.let { AndroidFilePickerBridge.resolveDocUriToPath(applicationContext, it) }
        pendingFileCallback?.invoke(path)
        pendingFileCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        AppContextHolder.appContext = applicationContext
        io.github.audiz.trnx.installTrnxServices(applicationContext)
        installSpotify(this)

        MediaPlaybackBridge.closeAppHandler = {
            try {
                finishAndRemoveTask()
            } catch (_: Throwable) {
                finishAffinity()
            }
        }

        AndroidFilePickerBridge.directoryPickerLauncher = { callback ->
            pendingDirectoryCallback = callback
            try {
                openDocumentTreeLauncher.launch(null)
            } catch (t: Throwable) {
                println("MainActivity: Ошибка launch OpenDocumentTree: ${t.message}")
                pendingDirectoryCallback = null
                callback(null)
            }
        }

        AndroidFilePickerBridge.filePickerLauncher = { callback ->
            pendingFileCallback = callback
            try {
                openDocumentLauncher.launch(arrayOf("audio/*", "application/ogg", "application/x-mpegurl", "audio/x-scpls"))
            } catch (t: Throwable) {
                println("MainActivity: Ошибка launch OpenDocument: ${t.message}")
                pendingFileCallback = null
                callback(null)
            }
        }

        val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        val crashFile = java.io.File(applicationContext.filesDir, "crash_log.txt")

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val stackTrace = throwable.stackTraceToString()
                System.err.println("CRITICAL UNCAUGHT EXCEPTION on thread ${thread.name}: $stackTrace")
                io.github.audiz.util.AppLogger.e("CrashHandler", "Критическая ошибка на потоке ${thread.name}", throwable)
                crashFile.writeText("Time: ${java.util.Date()}\nThread: ${thread.name}\n$stackTrace\n")
                // Следующий запуск не восстановит автоматически потенциально сломанную сессию.
                // Счётчик ранних сбоев сбрасывается только после стабильной работы приложения.
                val crashes = (io.github.audiz.loadAppConfig(io.github.audiz.AppConfigKeys.STARTUP_RECOVERY_CRASHES)
                    ?.toIntOrNull() ?: 0) + 1
                io.github.audiz.saveAppConfig(io.github.audiz.AppConfigKeys.STARTUP_RECOVERY_CRASHES, crashes.toString())
                io.github.audiz.saveAppConfig(io.github.audiz.AppConfigKeys.STARTUP_RECOVERY_PENDING, "true")
            } catch (_: Throwable) {}
            originalHandler?.uncaughtException(thread, throwable)
        }

        // Миграция и чтение старого журнала не должны задерживать первый кадр.
        lifecycleScope.launch(Dispatchers.IO) {
            AppContextHolder.migrateLargeConfigCaches()
            if (crashFile.exists()) {
                try {
                    val prevCrash = crashFile.readText()
                    if (prevCrash.isNotBlank()) {
                        io.github.audiz.util.AppLogger.e("CrashHandler", "Предыдущее аварийное завершение:\n$prevCrash")
                    }
                } catch (_: Throwable) {}
            }
        }

        // 🛡️ Безопасная обработка кнопки "Назад" на корневом экране (предотвращает падение Activity на некоторых Android)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                try {
                    // Безопасно сворачиваем плеер в фон (как в Spotify / Яндекс Музыке),
                    // сохраняя непрерывное воспроизведение и избегая крэша жизненного цикла Activity
                    if (!moveTaskToBack(false)) {
                        finish()
                    }
                } catch (e: Throwable) {
                    println("MainActivity: Ошибка при moveTaskToBack: ${e.message}")
                    try { finish() } catch (_: Throwable) {}
                }
            }
        })

        intent?.dataString?.let { url ->
            DeepLinkHandler.handleUrl(url)
        }

        val permissionsToRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionsToRequest.add(Manifest.permission.RECORD_AUDIO)
        }
        if (permissionsToRequest.isNotEmpty()) {
            requestPermissions(permissionsToRequest.toTypedArray(), 101)
        }

        setContent {
            App()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { url ->
            DeepLinkHandler.handleUrl(url)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        MediaPlaybackBridge.closeAppHandler = null
        AndroidFilePickerBridge.directoryPickerLauncher = null
        AndroidFilePickerBridge.filePickerLauncher = null
    }
}

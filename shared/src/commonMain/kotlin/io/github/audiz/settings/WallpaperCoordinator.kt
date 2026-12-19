package io.github.audiz.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AppConfigKeys
import io.github.audiz.DispatcherIO
import io.github.audiz.importCustomWallpaper
import io.github.audiz.loadAppConfig
import io.github.audiz.loadCustomWallpaper
import io.github.audiz.saveAppConfig
import io.github.audiz.ui.BackgroundPattern
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class WallpaperCoordinator(
    private val launchSafe: (suspend CoroutineScope.() -> Unit) -> Job,
) {
    var backgroundPattern by mutableStateOf(BackgroundPattern.Plain)
        private set
    var customWallpaperBytes by mutableStateOf<ByteArray?>(null)
        private set
    var isWallpaperImporting by mutableStateOf(false)
        private set
    var wallpaperImportError by mutableStateOf<String?>(null)
        private set

    private var backgroundPatternEdited = false
    private val backgroundPatternSaveLock = Mutex()

    fun loadInitial() {
        launchSafe {
            backgroundPatternSaveLock.withLock {
                val (saved, bytes) = withContext(DispatcherIO) {
                    val pattern = BackgroundPattern.fromKey(loadAppConfig(AppConfigKeys.BACKGROUND_PATTERN))
                    val loaded = try {
                        loadCustomWallpaper()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        AppLogger.e("WallpaperCoordinator", "Ошибка чтения изображения фона", error)
                        null
                    }
                    pattern to loaded
                }
                customWallpaperBytes = bytes
                if (!backgroundPatternEdited) {
                    backgroundPattern = if (saved == BackgroundPattern.CustomImage && bytes == null) {
                        BackgroundPattern.Plain
                    } else saved
                }
            }
        }
    }

    fun saveBackgroundPattern(pattern: BackgroundPattern) {
        if (isWallpaperImporting || (pattern == BackgroundPattern.CustomImage && customWallpaperBytes == null)) return
        wallpaperImportError = null
        backgroundPatternEdited = true
        backgroundPattern = pattern
        launchSafe {
            backgroundPatternSaveLock.withLock {
                withContext(DispatcherIO) { saveAppConfig(AppConfigKeys.BACKGROUND_PATTERN, pattern.key) }
            }
        }
    }

    fun showWallpaperPickerUnavailable() {
        wallpaperImportError = "Не удалось открыть системное окно выбора файла"
    }

    fun setCustomWallpaper(source: String) {
        if (isWallpaperImporting) return
        isWallpaperImporting = true
        wallpaperImportError = null
        launchSafe {
            try {
                backgroundPatternSaveLock.withLock {
                    val bytes = withContext(DispatcherIO) {
                        val imported = importCustomWallpaper(source) ?: return@withContext null
                        saveAppConfig(AppConfigKeys.BACKGROUND_PATTERN, BackgroundPattern.CustomImage.key)
                        imported
                    }
                    if (bytes == null) {
                        wallpaperImportError = "Не удалось открыть изображение"
                    } else {
                        backgroundPatternEdited = true
                        customWallpaperBytes = bytes
                        backgroundPattern = BackgroundPattern.CustomImage
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                wallpaperImportError = "Не удалось загрузить изображение"
                AppLogger.e("WallpaperCoordinator", "Ошибка загрузки изображения фона", error)
            } finally {
                isWallpaperImporting = false
            }
        }
    }
}

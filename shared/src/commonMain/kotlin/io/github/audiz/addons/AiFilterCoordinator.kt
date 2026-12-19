package io.github.audiz.addons

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AppConfigKeys
import io.github.audiz.DispatcherIO
import io.github.audiz.api.MusicRepository
import io.github.audiz.loadAppConfig
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.saveAppConfig
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

class AiFilterCoordinator(
    private val scope: CoroutineScope,
    private val repository: MusicRepository,
    private val getAccessToken: () -> String,
    private val onLikedArtistsUpdated: () -> Unit,
) {
    var aiFilterMode by mutableStateOf(
        loadAppConfig(AppConfigKeys.AI_FILTER_MODE)?.let { saved ->
            AiFilterMode.entries.firstOrNull { it.name == saved }
        } ?: AiFilterMode.LABELS
    )
        private set

    internal var aiBlacklist by mutableStateOf<AiBlacklist?>(null)
        private set

    val likedArtists = mutableStateListOf<FullArtistInfo>()

    private val settingsLock = Mutex()
    @Volatile
    private var likedArtistIds: Set<Long>? = null
    private var likedArtistsSyncJob: Job? = null

    fun loadBundledBlacklist() {
        scope.launch {
            try {
                aiBlacklist = loadBundledAiBlacklist()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("AiBlacklist", "Не удалось загрузить встроенную базу ИИ-музыки", e)
            }
        }
    }

    fun saveMode(mode: AiFilterMode) {
        aiFilterMode = mode
        syncLikedArtists()
        scope.launch {
            settingsLock.withLock {
                withContext(DispatcherIO) { saveAppConfig(AppConfigKeys.AI_FILTER_MODE, mode.name) }
            }
        }
    }

    fun resetLikedArtists() {
        likedArtistsSyncJob?.cancel()
        likedArtistsSyncJob = null
        likedArtistIds = null
        likedArtists.clear()
    }

    fun syncLikedArtists() {
        val token = getAccessToken()
        if (token.isBlank() || likedArtistsSyncJob?.isActive == true) return
        likedArtistsSyncJob = scope.launch {
            try {
                val artists = withContext(DispatcherIO) { repository.getLikedArtists() }
                if (getAccessToken() != token) return@launch
                likedArtistIds = artists.mapTo(linkedSetOf()) { it.id }
                likedArtists.clear()
                likedArtists.addAll(artists)
                onLikedArtistsUpdated()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e("AiFilterCoordinator", "Не удалось обновить список любимых артистов", e)
            }
        }
    }

    fun shouldSkipInWave(track: FullTrackInfo, isTrackLiked: () -> Boolean): Boolean =
        aiFilterMode == AiFilterMode.SKIP_IN_WAVE &&
            aiBlacklist?.shouldSkipInWave(track, likedArtistIds, isTrackLiked) == true
}

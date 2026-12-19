package io.github.audiz.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.audiz.AppConfigKeys
import io.github.audiz.DispatcherIO
import io.github.audiz.YandexCookieService
import io.github.audiz.ai.AiProviderConfig
import io.github.audiz.ai.AiProviderTestResult
import io.github.audiz.ai.AiWaveSettings
import io.github.audiz.ai.LlmClient
import io.github.audiz.api.MusicRepository
import io.github.audiz.api.PlusStatus
import io.github.audiz.dsp.AudioVisualizer
import io.github.audiz.network.ProxyConnectionTester
import io.github.audiz.network.ProxySettings
import io.github.audiz.network.ProxyTestResult
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.github.audiz.ui.HomeLayout
import io.github.audiz.ui.TrackTitleMarqueeMode
import io.github.audiz.ui.defaultAppTheme
import io.github.audiz.getDefaultMusicDir
import io.github.audiz.getPlatform
import io.github.audiz.loadAppConfig
import io.github.audiz.loadMusicStoragePath
import io.github.audiz.localFileExists
import io.github.audiz.loadSavedSessionToken
import io.github.audiz.saveAppConfig
import io.github.audiz.saveMusicStoragePath
import io.github.audiz.saveSessionToken

private val interfaceModes = setOf("mobile", "desktop", "car")
private val settingsJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class SettingsManager(
    private val repository: MusicRepository,
    private val onTokenUpdated: ((String) -> Unit)? = null,
    private val onStoragePathUpdated: ((String) -> Unit)? = null
) {
    var currentAccessToken by mutableStateOf("")
        private set

    var currentSessionCookie: String
        get() = currentAccessToken
        set(value) { currentAccessToken = value }

    val cookieService = YandexCookieService()
    var isExchangingToken by mutableStateOf(false)
        private set
    var authStatusMessage by mutableStateOf<String?>(null)
    var storageStatusMessage by mutableStateOf<String?>(null)

    var plusStatus by mutableStateOf<PlusStatus?>(null)
        private set
    private var plusRequest = 0

    suspend fun checkPlusSubscription() {
        val request = ++plusRequest
        val token = currentAccessToken
        plusStatus = null
        if (token.isBlank()) return
        val result = repository.getAccountPlusInfo()
        if (request == plusRequest && currentAccessToken == token) plusStatus = result
    }

    // 🎚️ Качество скачивания ("1" = low, "2" = high)
    var selectedQuality by mutableStateOf(loadAppConfig(AppConfigKeys.DOWNLOAD_QUALITY) ?: "1")
        private set

    // 🎨 Тема (System на macOS, Dark на остальных платформах)
    var appTheme by mutableStateOf(loadAppConfig(AppConfigKeys.APP_THEME) ?: defaultAppTheme())
        private set

    var accentColor by mutableStateOf(loadAppConfig(AppConfigKeys.ACCENT_COLOR) ?: "purple")
        private set

    /** Тонкая подстройка яркости акцента: -1 — максимально темнее, 0 — исходный цвет, 1 — максимально светлее. */
    var accentShade by mutableFloatStateOf(loadAccentAdjustment(AppConfigKeys.ACCENT_SHADE))
        private set

    /** Подстройка оттенка акцента к соседним цветам палитры: -1..1, 0 — исходный оттенок. */
    var accentTone by mutableFloatStateOf(loadAccentAdjustment(AppConfigKeys.ACCENT_TONE))
        private set

    var uiMode by mutableStateOf(
        loadAppConfig(AppConfigKeys.UI_MODE)?.takeIf { it in interfaceModes } ?: "mobile"
    )
        private set

    val isMobileUi: Boolean
        get() = uiMode != "desktop"

    var musicStoragePath by mutableStateOf(
        loadMusicStoragePath()?.takeIf { it.isNotBlank() && localFileExists(it) } ?: getDefaultMusicDir()
    )
        private set

    var isUiWatchdogEnabled by mutableStateOf(loadAppConfig(AppConfigKeys.UI_WATCHDOG_ENABLED) == "true")
        private set

    var isSpectrumVisualizerEnabled by mutableStateOf(AudioVisualizer.isEnabled)
        private set

    var isLyricsTranslationEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.LYRICS_TRANSLATION_ENABLED) != "false"
    )
        private set

    var trackTitleMarqueeMode by mutableStateOf(
        TrackTitleMarqueeMode.fromKey(loadAppConfig(AppConfigKeys.TRACK_TITLE_MARQUEE_MODE))
    )
        private set

    var isHomeHeroBackdropEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_HERO_BACKDROP_ENABLED) != "false"
    )
        private set

    var pinnedHomeHeroCoverUri by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_HERO_PINNED_COVER)?.takeIf { it.isNotBlank() }
    )
        private set

    var isHomeRowCoversEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_ROW_COVERS_ENABLED) != "false"
    )
        private set

    var isHomeRowCoversPinned by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_ROW_COVERS_PINNED) == "true"
    )
        private set

    var pinnedHomeQuickCoverUri by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_QUICK_PINNED_COVER)?.takeIf { it.isNotBlank() }
    )
        private set

    var pinnedHomeSecondaryCoverUri by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_SECONDARY_PINNED_COVER)?.takeIf { it.isNotBlank() }
    )
        private set

    var homeLayout by mutableStateOf(HomeLayout.parse(loadAppConfig(AppConfigKeys.HOME_LAYOUT)))
        private set

    var homeFreshSourceKey by mutableStateOf(
        loadAppConfig(AppConfigKeys.HOME_FRESH_SOURCE)?.takeIf { it.isNotBlank() }
    )
        private set

    var isMobilePlayerExpanded by mutableStateOf(
        loadAppConfig(AppConfigKeys.MOBILE_PLAYER_EXPANDED) == "true"
    )
        private set

    var lastAddToPlaylistTab by mutableIntStateOf(
        loadAppConfig(AppConfigKeys.LAST_ADD_TO_PLAYLIST_TAB)?.toIntOrNull() ?: 0
    )
        private set

    init {
        val savedSession = loadSavedSessionToken()
        if (!savedSession.isNullOrBlank()) {
            val cleanToken = YandexCookieService.extractAccessToken(savedSession)
            repository.updateAccessToken(cleanToken)
            currentAccessToken = cleanToken
        } else {
            val defaultToken = repository.getAccessToken()
            if (defaultToken.isNotBlank()) {
                saveSessionToken(defaultToken)
                currentAccessToken = defaultToken
            }
        }
        if (isUiWatchdogEnabled) {
            io.github.audiz.debug.UiWatchdog.start()
        }
    }

    fun saveQuality(quality: String) {
        selectedQuality = quality
        saveAppConfig(AppConfigKeys.DOWNLOAD_QUALITY, quality)
    }

    fun saveTheme(theme: String) {
        appTheme = theme
        saveAppConfig(AppConfigKeys.APP_THEME, theme)
    }

    fun saveAccentColor(color: String) {
        accentColor = color
        saveAppConfig(AppConfigKeys.ACCENT_COLOR, color)
    }

    /** Обновляет подстройку яркости; [persist] = false — только живой предпросмотр без записи в конфиг. */
    fun updateAccentShade(shade: Float, persist: Boolean) {
        val value = normalizeAccentAdjustment(shade)
        accentShade = value
        if (persist) saveAppConfig(AppConfigKeys.ACCENT_SHADE, value.toString())
    }

    /** Обновляет подстройку оттенка; [persist] = false — только живой предпросмотр без записи в конфиг. */
    fun updateAccentTone(tone: Float, persist: Boolean) {
        val value = normalizeAccentAdjustment(tone)
        accentTone = value
        if (persist) saveAppConfig(AppConfigKeys.ACCENT_TONE, value.toString())
    }

    private fun loadAccentAdjustment(key: String): Float =
        loadAppConfig(key)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f

    private fun normalizeAccentAdjustment(value: Float): Float =
        if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

    fun saveUiMode(mode: String) {
        if (mode !in interfaceModes) return
        uiMode = mode
        saveAppConfig(AppConfigKeys.UI_MODE, mode)
    }

    fun saveMusicPath(newPath: String) {
        if (newPath.isBlank()) return
        saveMusicStoragePath(newPath)
        musicStoragePath = newPath
        onStoragePathUpdated?.invoke(newPath)
    }

    fun saveNewToken(tokenOrUrl: String, onComplete: ((Boolean) -> Unit)? = null) {
        val cleanToken = YandexCookieService.extractAccessToken(tokenOrUrl)
        if (cleanToken.isBlank()) {
            authStatusMessage = "❌ Вставьте токен или ссылку"
            onComplete?.invoke(false)
            return
        }
        saveSessionToken(cleanToken)
        repository.updateAccessToken(cleanToken)
        plusStatus = null
        currentAccessToken = cleanToken
        authStatusMessage = "✅ Токен успешно сохранен и применен!"
        onComplete?.invoke(true)
        onTokenUpdated?.invoke(cleanToken)
    }

    fun saveNewSession(tokenOrCookie: String) {
        saveNewToken(tokenOrCookie)
    }

    fun exchangeTokenForSession(tokenOrUrl: String, onComplete: ((Boolean) -> Unit)? = null) {
        saveNewToken(tokenOrUrl, onComplete)
    }

    fun toggleUiWatchdog(enabled: Boolean) {
        isUiWatchdogEnabled = enabled
        saveAppConfig(AppConfigKeys.UI_WATCHDOG_ENABLED, enabled.toString())
        if (enabled) {
            io.github.audiz.debug.UiWatchdog.start()
        } else {
            io.github.audiz.debug.UiWatchdog.stop()
        }
    }

    fun toggleSpectrumVisualizer(enabled: Boolean) {
        isSpectrumVisualizerEnabled = enabled
        AudioVisualizer.setEnabled(enabled)
    }

    fun toggleLyricsTranslation(enabled: Boolean) {
        isLyricsTranslationEnabled = enabled
        saveAppConfig(AppConfigKeys.LYRICS_TRANSLATION_ENABLED, enabled.toString())
    }

    fun saveTrackTitleMarqueeMode(mode: TrackTitleMarqueeMode) {
        trackTitleMarqueeMode = mode
        saveAppConfig(AppConfigKeys.TRACK_TITLE_MARQUEE_MODE, mode.key)
    }

    fun toggleHomeHeroBackdrop(enabled: Boolean) {
        isHomeHeroBackdropEnabled = enabled
        saveAppConfig(AppConfigKeys.HOME_HERO_BACKDROP_ENABLED, enabled.toString())
    }

    fun savePinnedHomeHeroCover(coverUri: String?) {
        val normalized = coverUri?.takeIf { it.isNotBlank() }
        pinnedHomeHeroCoverUri = normalized
        saveAppConfig(AppConfigKeys.HOME_HERO_PINNED_COVER, normalized.orEmpty())
    }

    fun toggleHomeRowCovers(enabled: Boolean) {
        isHomeRowCoversEnabled = enabled
        saveAppConfig(AppConfigKeys.HOME_ROW_COVERS_ENABLED, enabled.toString())
    }

    fun savePinnedHomeRowCovers(pinned: Boolean, quickCoverUri: String?, secondaryCoverUri: String?) {
        val quick = quickCoverUri?.takeIf { pinned && it.isNotBlank() }
        val secondary = secondaryCoverUri?.takeIf { pinned && it.isNotBlank() }
        isHomeRowCoversPinned = pinned
        pinnedHomeQuickCoverUri = quick
        pinnedHomeSecondaryCoverUri = secondary
        saveAppConfig(AppConfigKeys.HOME_ROW_COVERS_PINNED, pinned.toString())
        saveAppConfig(AppConfigKeys.HOME_QUICK_PINNED_COVER, quick.orEmpty())
        saveAppConfig(AppConfigKeys.HOME_SECONDARY_PINNED_COVER, secondary.orEmpty())
    }

    fun saveHomeLayout(layout: HomeLayout) {
        homeLayout = layout
        saveAppConfig(AppConfigKeys.HOME_LAYOUT, layout.serialize())
    }

    fun saveHomeFreshSource(key: String?) {
        homeFreshSourceKey = key
        saveAppConfig(AppConfigKeys.HOME_FRESH_SOURCE, key.orEmpty())
    }

    fun saveMobilePlayerExpanded(expanded: Boolean) {
        isMobilePlayerExpanded = expanded
        saveAppConfig(AppConfigKeys.MOBILE_PLAYER_EXPANDED, expanded.toString())
    }

    fun saveLastAddToPlaylistTab(index: Int) {
        lastAddToPlaylistTab = index
        saveAppConfig(AppConfigKeys.LAST_ADD_TO_PLAYLIST_TAB, index.toString())
    }

    var proxySettings by mutableStateOf(loadProxySettings())
        private set

    var isYouTubeEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.YOUTUBE_ENABLED)?.toBooleanStrictOrNull() ?: false
    )
        private set

    var isSoundCloudEnabled by mutableStateOf(
        loadAppConfig(AppConfigKeys.SOUNDCLOUD_ENABLED)?.toBooleanStrictOrNull() ?: false
    )
        private set

    var isTestingProxy by mutableStateOf(false)
        private set

    var proxyTestResult by mutableStateOf<ProxyTestResult?>(null)
        private set

    var isTestingYouTubeRadio by mutableStateOf(false)
        private set

    var youTubeRadioTestResult by mutableStateOf<ProxyTestResult?>(null)
        private set

    init {
        repository.updateProxy(proxySettings)
    }

    fun saveProxySettings(settings: ProxySettings) {
        val normalized = settings.normalized()
        proxySettings = normalized
        proxyTestResult = null
        youTubeRadioTestResult = null
        saveAppConfig(AppConfigKeys.PROXY_SETTINGS, settingsJson.encodeToString(normalized))
        repository.updateProxy(normalized)
        io.github.audiz.stream.LocalStreamProxy.invalidateAllSessions()
    }

    fun toggleYouTubeEnabled(enabled: Boolean) {
        if (isYouTubeEnabled == enabled) return
        isYouTubeEnabled = enabled
        saveAppConfig(AppConfigKeys.YOUTUBE_ENABLED, enabled.toString())
    }

    fun toggleSoundCloudEnabled(enabled: Boolean) {
        if (isSoundCloudEnabled == enabled) return
        isSoundCloudEnabled = enabled
        saveAppConfig(AppConfigKeys.SOUNDCLOUD_ENABLED, enabled.toString())
    }

    suspend fun testProxyConnection(settings: ProxySettings) {
        isTestingProxy = true
        proxyTestResult = null
        try {
            proxyTestResult = withContext(DispatcherIO) {
                ProxyConnectionTester.test(settings)
            }
        } finally {
            isTestingProxy = false
        }
    }

    suspend fun testYouTubeRadio(settings: ProxySettings) {
        isTestingYouTubeRadio = true
        youTubeRadioTestResult = null
        try {
            youTubeRadioTestResult = withContext(DispatcherIO) {
                ProxyConnectionTester.testYouTubeRadio(settings)
            }
        } finally {
            isTestingYouTubeRadio = false
        }
    }

    private fun loadProxySettings(): ProxySettings {
        val raw = loadAppConfig(AppConfigKeys.PROXY_SETTINGS) ?: return ProxySettings()
        return runCatching { settingsJson.decodeFromString<ProxySettings>(raw) }
            .getOrDefault(ProxySettings())
    }

    var aiWaveSettings by mutableStateOf(loadAiWaveSettings())
        private set

    var testingAiProviderId by mutableStateOf<String?>(null)
        private set

    var aiProviderTestResults by mutableStateOf<Map<String, AiProviderTestResult>>(emptyMap())
        private set

    fun saveAiWaveSettings(settings: AiWaveSettings) {
        val normalized = settings.copy(providers = settings.providers.map { it.normalized() })
        aiWaveSettings = normalized
        saveAppConfig(AppConfigKeys.AI_WAVE_SETTINGS, settingsJson.encodeToString(normalized))
    }

    fun toggleAiWaveEnabled(enabled: Boolean) {
        if (aiWaveSettings.enabled == enabled) return
        saveAiWaveSettings(aiWaveSettings.copy(enabled = enabled))
    }

    fun toggleAiBatchSanitizer(enabled: Boolean) {
        if (aiWaveSettings.enableBatchSanitizer == enabled) return
        saveAiWaveSettings(aiWaveSettings.copy(enableBatchSanitizer = enabled))
    }

    fun toggleAiSkipRecovery(enabled: Boolean) {
        if (aiWaveSettings.enableSkipRecovery == enabled) return
        saveAiWaveSettings(aiWaveSettings.copy(enableSkipRecovery = enabled))
    }

    fun toggleAiDailyWaves(enabled: Boolean) {
        if (aiWaveSettings.enableDailyWaves == enabled) return
        saveAiWaveSettings(aiWaveSettings.copy(enableDailyWaves = enabled))
    }

    fun upsertAiProvider(provider: AiProviderConfig) {
        val clean = provider.normalized()
        val list = aiWaveSettings.providers.toMutableList()
        val existingIdx = list.indexOfFirst { it.id == clean.id }
        val wasEmpty = list.isEmpty()
        if (existingIdx >= 0) {
            list[existingIdx] = clean
        } else {
            list.add(clean)
        }
        aiProviderTestResults = aiProviderTestResults - clean.id
        // Auto-enable AI Wave when the user adds their first usable provider.
        val shouldEnable = aiWaveSettings.enabled || (wasEmpty && clean.isUsable)
        saveAiWaveSettings(aiWaveSettings.copy(enabled = shouldEnable, providers = list))
    }

    fun removeAiProvider(providerId: String) {
        val updated = aiWaveSettings.providers.filterNot { it.id == providerId }
        aiProviderTestResults = aiProviderTestResults - providerId
        saveAiWaveSettings(aiWaveSettings.copy(providers = updated))
    }

    fun toggleAiProviderEnabled(providerId: String, enabled: Boolean) {
        val updated = aiWaveSettings.providers.map { p ->
            if (p.id == providerId) p.copy(enabled = enabled) else p
        }
        saveAiWaveSettings(aiWaveSettings.copy(providers = updated))
    }

    fun moveAiProvider(providerId: String, delta: Int) {
        val list = aiWaveSettings.providers.toMutableList()
        val index = list.indexOfFirst { it.id == providerId }
        if (index < 0) return
        val target = (index + delta).coerceIn(0, list.lastIndex)
        if (target == index) return
        val item = list.removeAt(index)
        list.add(target, item)
        saveAiWaveSettings(aiWaveSettings.copy(providers = list))
    }

    suspend fun testAiProviderConnection(provider: AiProviderConfig, client: LlmClient) {
        testingAiProviderId = provider.id
        try {
            val result = withContext(DispatcherIO) { client.testConnection(provider) }
            aiProviderTestResults = aiProviderTestResults + (provider.id to result)
        } finally {
            if (testingAiProviderId == provider.id) {
                testingAiProviderId = null
            }
        }
    }

    private fun loadAiWaveSettings(): AiWaveSettings {
        val raw = loadAppConfig(AppConfigKeys.AI_WAVE_SETTINGS) ?: return AiWaveSettings()
        return runCatching { settingsJson.decodeFromString<AiWaveSettings>(raw) }
            .getOrDefault(AiWaveSettings())
    }
}

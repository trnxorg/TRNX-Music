package io.github.audiz.ui

import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import io.github.audiz.search.MusicServices
import io.github.audiz.search.SearchSource
import org.jetbrains.compose.resources.DrawableResource
import yandexmusicdownloader.shared.generated.resources.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import io.github.audiz.addons.AiFilterMode
import io.github.audiz.api.PlusStatus
import io.github.audiz.fckcensor.FckCensorControl
import io.github.audiz.ai.AiProviderConfig
import io.github.audiz.ai.AiProviderTestResult
import io.github.audiz.ai.AiTokenUsageStats
import io.github.audiz.ai.AiWaveSettings
import io.github.audiz.network.ProxyScope
import io.github.audiz.network.ProxySettings
import io.github.audiz.network.ProxyTestResult
import io.github.audiz.network.ProxyType
import io.github.audiz.player.RecentPlaybackHistory
import io.github.audiz.player.VolumeNormalization
import androidx.compose.ui.unit.dp
import org.trnx.music.handheld.handheldFocusGroup

data class SettingsState(
    val isRecordToDiskActive: Boolean = false,
    val isRecordOnlyListenedActive: Boolean = false,
    val selectedQuality: String = "1",
    val appTheme: String = defaultAppTheme(),
    val accentColor: String = "purple",
    val accentShade: Float = 0f,
    val accentTone: Float = 0f,
    val musicStoragePath: String = "",
    val currentAccessToken: String = "",
    val authStatusMessage: String? = null,
    val isFetchingYnison: Boolean = false,
    val ynisonWaveSessionId: String? = null,
    val ynisonHost: String? = null,
    val ynisonError: String? = null,
    val storageStatusMessage: String? = null,
    val uiMode: String = "mobile",
    val crossfadeSeconds: Int = 3,
    val isYouTubeVolumeNormalizationEnabled: Boolean = true,
    val isYandexVolumeNormalizationEnabled: Boolean = false,
    val youtubeLoudnessOffsetDb: Float = VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB.toFloat(),
    val yandexLoudnessOffsetDb: Float = VolumeNormalization.DEFAULT_YANDEX_OFFSET_DB.toFloat(),
    val isUiWatchdogActive: Boolean = false,
    val plusStatus: PlusStatus? = null,
    val aiFilterMode: AiFilterMode = AiFilterMode.LABELS,
    val aiBlacklistVersion: Int? = null,
    val fckCensorControl: FckCensorControl = FckCensorControl.BOTH,
    val fckSourcesStatus: String? = null,
    val fckProbeInProgress: Boolean = false,
    val fckRecentReplacements: List<String> = emptyList(),
    val waveLoopProtectionEnabled: Boolean = false,
    val waveLoopHistoryLimit: Int = RecentPlaybackHistory.MAX_TRACKS,
    val waveSoundCloudEnabled: Boolean = false,
    val backgroundPattern: BackgroundPattern = BackgroundPattern.Plain,
    val backgroundColor: AppBackgroundColor = AppBackgroundColor.MONO,
    val wallpaperDim: Int = 0,
    val customWallpaper: ImageBitmap? = null,
    val isWallpaperImporting: Boolean = false,
    val wallpaperImportError: String? = null,
    val isSpectrumVisualizerEnabled: Boolean = true,
    val isLyricsTranslationEnabled: Boolean = true,
    val trackTitleMarqueeMode: TrackTitleMarqueeMode = TrackTitleMarqueeMode.BOUNCE,
    val isHomeHeroBackdropEnabled: Boolean = true,
    val isHomeHeroCoverPinned: Boolean = false,
    val canPinHomeHeroCover: Boolean = false,
    val isHomeRowCoversEnabled: Boolean = true,
    val isHomeRowCoversPinned: Boolean = false,
    val homeLayout: HomeLayout = HomeLayout(),
    val homeFreshSourceKey: String? = null,
    val homeFreshSources: List<HomeFreshSource> = emptyList(),
    val proxySettings: ProxySettings = ProxySettings(),
    val isTestingProxy: Boolean = false,
    val proxyTestResult: ProxyTestResult? = null,
    val isTestingYouTubeRadio: Boolean = false,
    val youTubeRadioTestResult: ProxyTestResult? = null,
    val tasteStatistics: io.github.audiz.wave.TasteStatisticsSnapshot? = null,
    val isTasteStatisticsLoading: Boolean = false,
    val isTasteExporting: Boolean = false,
    val tasteExportPath: String? = null,
    val tasteExportMessage: String? = null,
    val aiWaveSettings: AiWaveSettings = AiWaveSettings(),
    val aiTokenUsageStats: AiTokenUsageStats = AiTokenUsageStats(),
    val testingAiProviderId: String? = null,
    val aiProviderTestResults: Map<String, AiProviderTestResult> = emptyMap(),
)

data class SettingsActions(
    val onClose: () -> Unit = {},
    val onToggleRecordToDisk: (Boolean) -> Unit = {},
    val onToggleRecordOnlyListened: (Boolean) -> Unit = {},
    val onSaveQuality: (String) -> Unit = {},
    val onSaveTheme: (String) -> Unit = {},
    val onSaveAccentColor: (String) -> Unit = {},
    val onChangeAccentShade: (shade: Float, persist: Boolean) -> Unit = { _, _ -> },
    val onChangeAccentTone: (tone: Float, persist: Boolean) -> Unit = { _, _ -> },
    val onSaveMusicPath: (String) -> Unit = {},
    val onSaveToken: (token: String, onComplete: (Boolean) -> Unit) -> Unit = { _, _ -> },
    val onClearAuthStatus: () -> Unit = {},
    val onFetchYnisonSession: () -> Unit = {},
    val onClearPlaylistsCache: () -> Unit = {},
    val onClearAllDownloadedMusic: () -> Unit = {},
    val onOpenEqualizer: ((initialTab: Int) -> Unit)? = null,
    val onOpenLogs: (() -> Unit)? = null,
    val onSaveUiMode: (String) -> Unit = {},
    val onSaveCrossfade: (Int) -> Unit = {},
    val onToggleYouTubeVolumeNormalization: (Boolean) -> Unit = {},
    val onToggleYandexVolumeNormalization: (Boolean) -> Unit = {},
    val onSaveYouTubeLoudnessOffsetDb: (Float) -> Unit = {},
    val onSaveYandexLoudnessOffsetDb: (Float) -> Unit = {},
    val onToggleUiWatchdog: (Boolean) -> Unit = {},
    val onRefreshPlusSubscription: () -> Unit = {},
    val onProjectOpened: () -> Unit = {},
    val onSaveAiFilterMode: (AiFilterMode) -> Unit = {},
    val onSaveFckCensorControl: (FckCensorControl) -> Unit = {},
    val onProbeFckSources: () -> Unit = {},
    val onResetFckMatchCache: () -> Unit = {},
    val onToggleWaveLoopProtection: (Boolean) -> Unit = {},
    val onSaveWaveLoopHistoryLimit: (Int) -> Unit = {},
    val onToggleWaveSoundCloud: (Boolean) -> Unit = {},
    val onSaveBackgroundPattern: (BackgroundPattern) -> Unit = {},
    val onSaveBackgroundColor: (AppBackgroundColor) -> Unit = {},
    val onSaveWallpaperDim: (Int) -> Unit = {},
    val onRuTrackerReady: () -> Unit = {},
    val onChooseWallpaper: () -> Unit = {},
    val onToggleSpectrumVisualizer: (Boolean) -> Unit = {},
    val onToggleLyricsTranslation: (Boolean) -> Unit = {},
    val onSaveTrackTitleMarqueeMode: (TrackTitleMarqueeMode) -> Unit = {},
    val onToggleHomeHeroBackdrop: (Boolean) -> Unit = {},
    val onToggleHomeHeroCoverPinned: (Boolean) -> Unit = {},
    val onToggleHomeRowCovers: (Boolean) -> Unit = {},
    val onToggleHomeRowCoversPinned: (Boolean) -> Unit = {},
    val onSaveHomeLayout: (HomeLayout) -> Unit = {},
    val onSaveHomeFreshSource: (String?) -> Unit = {},
    val onServicesChanged: () -> Unit = {},
    val onYoutubeLogout: () -> Unit = {},
    val onCloudChanged: () -> Unit = {},
    val onSaveProxySettings: (ProxySettings) -> Unit = {},
    val onTestProxyConnection: (ProxySettings) -> Unit = {},
    val onTestYouTubeRadio: (ProxySettings) -> Unit = {},
    val onRefreshTasteStatistics: () -> Unit = {},
    val onExportWaveDiagnostics: () -> Unit = {},
    val onPlayTasteTrackList: (tracks: List<io.github.audiz.models.FullTrackInfo>, startTrack: io.github.audiz.models.FullTrackInfo?) -> Unit = { _, _ -> },
    val isTasteTrackLiked: (io.github.audiz.models.FullTrackInfo) -> Boolean? = { null },
    val onToggleTasteTrackLike: (io.github.audiz.models.FullTrackInfo) -> Unit = {},
    val onToggleAiWaveEnabled: (Boolean) -> Unit = {},
    val onToggleAiBatchSanitizer: (Boolean) -> Unit = {},
    val onToggleAiSkipRecovery: (Boolean) -> Unit = {},
    val onToggleAiDailyWaves: (Boolean) -> Unit = {},
    val onUpsertAiProvider: (AiProviderConfig) -> Unit = {},
    val onRemoveAiProvider: (String) -> Unit = {},
    val onToggleAiProviderEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onMoveAiProvider: (String, Int) -> Unit = { _, _ -> },
    val onTestAiProvider: (AiProviderConfig) -> Unit = {},
)

@Composable
internal fun SettingsDialog(
    visible: Boolean,
    state: SettingsState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    fromRuTrackerSearch: Boolean = false,
    fromYoutubeError: Boolean = false,
    fromHome: SearchSource? = null,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val direct = fromRuTrackerSearch || fromYoutubeError || fromHome != null
    var selectedSection by remember(fromRuTrackerSearch, fromYoutubeError, fromHome) {
        mutableStateOf(if (direct) SettingsSection.Account else null)
    }
    val currentSection = selectedSection
    var selectedPage by remember(fromRuTrackerSearch, fromYoutubeError, fromHome) {
        mutableStateOf(when {
            fromRuTrackerSearch -> SettingsPage.RuTracker
            fromYoutubeError || fromHome == SearchSource.YOUTUBE_MUSIC -> SettingsPage.Youtube
            fromHome == SearchSource.YANDEX -> SettingsPage.Yandex
            fromHome == SearchSource.SOUNDCLOUD -> SettingsPage.SoundCloud
            fromHome == SearchSource.DEEZER -> SettingsPage.Deezer
            else -> null
        })
    }
    val currentPage = selectedPage?.takeIf { it.section == currentSection }

    fun clearFocus() {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun goBack() {
        clearFocus()
        when {
            direct -> actions.onClose()
            currentPage != null -> selectedPage = null
            currentSection != null -> selectedSection = null
            else -> actions.onClose()
        }
    }

    LaunchedEffect(visible) {
        if (visible) {
            clearFocus()
        } else {
            selectedSection = null
            selectedPage = null
        }
    }
    BackHandler(enabled = visible, onBack = ::goBack)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        val settingsScrollState = key(currentSection, currentPage) { rememberScrollState() }

        Surface(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().appWallpaper()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                val horizontalPadding = if (maxWidth < 450.dp) 12.dp else 16.dp
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = horizontalPadding, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (currentSection != null) {
                            TopBarIconButton(
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = if (direct) "Назад" else currentPage?.section?.title ?: "К разделам настроек",
                                size = 40.dp,
                                onClick = ::goBack,
                            )
                        }
                        Text(
                            text = currentPage?.title ?: currentSection?.title ?: "Настройки",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TopBarIconButton(
                            icon = Icons.Filled.Close,
                            contentDescription = "Закрыть настройки",
                            size = 40.dp,
                            outlined = true,
                            onClick = {
                                clearFocus()
                                actions.onClose()
                            },
                        )
                    }
                    HorizontalDivider()

                    Box(modifier = Modifier.fillMaxWidth().weight(1f).handheldFocusGroup(visible)) {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .verticalScroll(settingsScrollState)
                                .padding(start = horizontalPadding, end = horizontalPadding + 8.dp)
                                .padding(vertical = if (currentSection == null) 0.dp else 12.dp)
                        ) {
                            if (currentSection == null) {
                                SettingsSectionMenu(state, onOpen = { selectedSection = it })
                            } else if (currentSection.blocks.isEmpty() && currentPage == null) {
                                SettingsPage.entries.filter { it.section == currentSection }.forEach { page ->
                                    if (!page.visible) return@forEach
                                    SettingsMenuRow(page.title, page.icon, page.summary(state), page.logo) {
                                        selectedPage = page
                                    }
                                }
                            } else {
                                val blocks = currentPage?.let { listOf(it.block) } ?: currentSection.blocks
                                blocks.forEachIndexed { index, block ->
                                    if (index > 0) {
                                        Spacer(Modifier.height(12.dp))
                                        HorizontalDivider()
                                        Spacer(Modifier.height(8.dp))
                                    }
                                    block.Content(state, actions)
                                }
                            }
                        }

                        PlatformScrollbar(
                            state = settingsScrollState,
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

private enum class SettingsPage(
    val section: SettingsSection, val block: SettingsBlock, private val nameInMenu: String = "",
    val icon: ImageVector? = null, private val source: SearchSource? = null,
) {
    Services(SettingsSection.Account, SettingsBlock.Services, "Сервисы", Icons.Filled.Checklist),
    Yandex(SettingsSection.Account, SettingsBlock.YandexAccount, source = SearchSource.YANDEX),
    Youtube(SettingsSection.Account, SettingsBlock.Youtube, source = SearchSource.YOUTUBE_VIDEO),
    Deezer(SettingsSection.Account, SettingsBlock.Deezer, source = SearchSource.DEEZER),
    SoundCloud(SettingsSection.Account, SettingsBlock.SoundCloud, source = SearchSource.SOUNDCLOUD),
    Spotify(SettingsSection.Account, SettingsBlock.Spotify, source = SearchSource.SPOTIFY),
    RuTracker(SettingsSection.Account, SettingsBlock.RuTracker, "RuTracker"),
    FckCensor(SettingsSection.Addons, SettingsBlock.FckCensor, "Версии треков", Icons.Filled.Lock),
    AiFilter(SettingsSection.Addons, SettingsBlock.AiFilter, "Фильтр ИИ-музыки", Icons.Filled.GraphicEq);

    private val catalog get() = if (this == Youtube && SearchSource.YOUTUBE_VIDEO !in MusicServices.enabled)
        SearchSource.YOUTUBE_MUSIC else source
    val title get() = catalog?.label ?: nameInMenu
    val logo get() = if (this == RuTracker) Res.drawable.mono_rutracker else catalog?.monoLogo
    val visible get() = when (this) {
        Yandex -> true // The main library still uses this account.
        RuTracker -> MusicServices.current.torrents && io.github.audiz.torrent.Trackers.direct != null
        else -> catalog?.let { it in MusicServices.enabled } ?: true
    }

    fun summary(state: SettingsState): String = when (this) {
        Services -> "Выбор источников для поиска и других версий треков"
        Yandex -> if (state.currentAccessToken.isBlank()) "Вход для доступа к коллекции" else "Аккаунт подключён"
        Youtube -> when {
            io.github.audiz.fckcensor.YoutubeEngines.installed == null -> "Аккаунт и вход"
            SearchSource.YOUTUBE_MUSIC !in MusicServices.enabled -> "Воспроизведение и обновление yt-dlp"
            else -> "Воспроизведение, аккаунт и обновление yt-dlp"
        }
        Deezer -> if (io.github.audiz.fckcensor.DeezerGateway.isLoggedIn) "Аккаунт подключён" else "Вход в Deezer"
        SoundCloud -> if (io.github.audiz.soundcloud.SoundCloud.client?.hasSession() == true)
            "Аккаунт подключён" else "Вход для Go+ и загрузки оригиналов"
        RuTracker -> "Вход и проверка сессии форума"
        Spotify -> when (io.github.audiz.search.SpotifyEntry.signedIn) {
            true -> io.github.audiz.search.SpotifyEntry.plan?.let { "Spotify $it" } ?: "Аккаунт подключён"
            false -> "Вход в Spotify"
            null -> "Вход и проверка аккаунта"
        }
        FckCensor -> state.fckCensorControl.title
        AiFilter -> state.aiFilterMode.title
    }
}

private enum class SettingsSection(
    val title: String,
    val icon: ImageVector,
    val blocks: List<SettingsBlock>
) {
    Account("Аккаунты и источники", Icons.Filled.PersonOutline, emptyList()),
    Controls("Управление", Icons.Filled.Gamepad, listOf(SettingsBlock.Controls)),
    Sound("Звук", Icons.Filled.GraphicEq, listOf(SettingsBlock.VolumeNormalization, SettingsBlock.Crossfade, SettingsBlock.Equalizer)),
    Downloads(
        "Загрузки", Icons.Filled.Download,
        listOf(SettingsBlock.DownloadQuality, SettingsBlock.RecordToDisk, SettingsBlock.DownloadFolder, SettingsBlock.Storage)
    ),
    Appearance(
        "Оформление",
        Icons.Filled.Palette,
        listOf(
            SettingsBlock.Theme,
            SettingsBlock.Background,
            SettingsBlock.InterfaceMode,
            SettingsBlock.SpectrumVisualizer,
            SettingsBlock.TrackTitleMarquee,
            SettingsBlock.LyricsTranslation,
        )
    ),
    Home(
        "Главная", Icons.Filled.Home,
        listOf(SettingsBlock.HomeBackgrounds, SettingsBlock.HomeSections, SettingsBlock.HomeFreshSource)
    ),
    Network("Сеть и прокси", Icons.Filled.Public, listOf(SettingsBlock.Proxy)),
    MyWave(
        "Настройки волны",
        Icons.Filled.Waves,
        listOf(SettingsBlock.WaveAi, SettingsBlock.WaveLoopProtection, SettingsBlock.WaveSoundCloud, SettingsBlock.WaveConnection)
    ),
    Statistics("Статистика прослушиваний", Icons.Filled.Insights, listOf(SettingsBlock.TasteStatistics)),
    Addons("Дополнения", Icons.Filled.Extension, emptyList()),
    Diagnostics("Диагностика", Icons.Filled.MonitorHeart, listOf(SettingsBlock.Logs)),
    Support("Поддержать проект", Icons.Filled.FavoriteBorder, listOf(SettingsBlock.Support));

    fun summary(state: SettingsState): String? = when (this) {
        Controls -> "Геймпад, подсказки и перемотка"
        Sound -> {
            val crossfade = if (state.crossfadeSeconds == 0) "Стык" else "Переход ${state.crossfadeSeconds}с"
            val norm = when {
                state.isYouTubeVolumeNormalizationEnabled && state.isYandexVolumeNormalizationEnabled ->
                    "Выравнивание: YT + Яндекс"
                state.isYouTubeVolumeNormalizationEnabled -> "Выравнивание: YT"
                state.isYandexVolumeNormalizationEnabled -> "Выравнивание: Яндекс"
                else -> "Выравнивание выкл"
            }
            "$norm · $crossfade"
        }
        Downloads -> if (state.selectedQuality == "1") "Оптимальное качество" else "Максимальное качество"
        Appearance -> {
            val theme = when (state.appTheme) {
                "Light" -> "Светлая"
                "Dark" -> "Тёмная"
                else -> "Как в системе"
            }
            "$theme · ${AppAccentColor.fromKey(state.accentColor).title}"
        }
        Home -> "${state.homeLayout.visibleSections.size} из ${HomeSection.entries.size} блоков на главной"
        Network -> {
            val proxy = state.proxySettings
            if (!proxy.isConfigured) {
                "Системная сеть"
            } else {
                val proto = if (proxy.type == ProxyType.SOCKS5) "SOCKS5" else "HTTP"
                val scopeLabel = if (proxy.scope == ProxyScope.EXTERNAL_ONLY) "внешние" else "с Яндексом"
                "$proto · ${proxy.host}:${proxy.port} · $scopeLabel"
            }
        }
        MyWave -> buildList {
            if (state.aiWaveSettings.isReady) add("ИИ-волна")
            if (state.waveLoopProtectionEnabled) add("Защита от повторов")
            if (SearchSource.SOUNDCLOUD in MusicServices.enabled && state.waveSoundCloudEnabled) add("SoundCloud")
        }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        Statistics -> state.tasteStatistics?.let { "Дослушано треков — ${it.totalCompletedPlays}" }
        Addons -> "Версии треков · ${state.fckCensorControl.title}"
        Account -> SettingsPage.entries.filter { it.section == Account && it.visible }.joinToString(" · ") { it.title }
        Diagnostics, Support -> null
    }
}

@Composable
private fun SettingsSectionMenu(state: SettingsState, onOpen: (SettingsSection) -> Unit) {
    val handheld = org.trnx.music.handheld.LocalHandheldControls.current != null
    SettingsSection.entries.forEach { section ->
        if (section == SettingsSection.Controls && !handheld) return@forEach
        SettingsMenuRow(section.title, section.icon, section.summary(state)) { onOpen(section) }
    }
}

@Composable
private fun SettingsMenuRow(title: String, icon: ImageVector?, summary: String?, logo: DrawableResource? = null, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (logo != null) ServiceLogo(logo)
        else if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            summary?.let {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(
            Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

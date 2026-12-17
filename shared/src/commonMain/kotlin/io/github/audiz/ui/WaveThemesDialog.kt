@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.models.ThematicWavePreset
import io.github.audiz.models.WaveThemeCategory
import io.github.audiz.models.WaveThemeOption
import io.github.audiz.wave.OurWaveSeeds
import io.github.audiz.wave.WaveCatalogOrganizer
import io.github.audiz.wave.WaveEngineSource
import io.github.audiz.wave.WaveGenreFamilyGroup
import io.github.audiz.wave.WaveManager
import io.github.audiz.wave.WaveTitleFormatter
import io.github.audiz.wave.ai.AiDailyWaveCard
import io.github.audiz.wave.ai.rememberAiVoiceInput
import io.github.audiz.wave.resolveWaveEngineSource

internal data class WaveThemesUiState(
    val recentThematicWaves: List<ThematicWavePreset>,
    val personalWaveStations: List<WaveThemeOption>,
    val suggestedWaveArtists: List<WaveThemeOption>,
    val currentWaveTrackCandidate: WaveThemeOption?,
    val waveCategories: List<WaveThemeCategory>,
    val currentWaveTitle: String? = null,
    val currentWaveSeeds: List<String>,
    val activeWaveSource: WaveEngineSource = WaveEngineSource.YANDEX,
    val isWaveFallback: Boolean = false,
    val isYouTubeEnabled: Boolean = false,
    val isWaveMode: Boolean,
    val isWaveLoading: Boolean,
    val isWaveCatalogLoading: Boolean,
    val canLoadCatalog: Boolean,
    val genreAffinity: Map<String, Int>,
    val isAiWaveReady: Boolean = false,
    val hasAiCloudStt: Boolean = false,
    val isAiDailyWavesEnabled: Boolean = true,
    val isAiPlanningWave: Boolean = false,
    val aiDailyWaves: List<AiDailyWaveCard> = emptyList(),
    val isAiDailyWavesLoading: Boolean = false,
    val aiDailyWavesError: String? = null,
    val initialFocusAiPrompt: Boolean = false,
)

internal data class WaveThemesActions(
    val onLoadCatalog: (forceRefresh: Boolean) -> Unit,
    val onStartThematicWave: (title: String, seeds: List<String>) -> Unit,
    val onSelectWaveTheme: (ThematicWavePreset?) -> Unit,
    val onStartAiPromptWave: (prompt: String) -> Unit = {},
    val onStartAiDailyWave: (card: AiDailyWaveCard) -> Unit = {},
    val onLoadAiDailyWaves: (forceRefresh: Boolean) -> Unit = {},
    val onOpenAiWaveSettings: () -> Unit = {},
    val onTranscribeVoicePrompt: (suspend (ByteArray) -> Result<String>)? = null,
    val onVoiceRecordingChanged: (Boolean) -> Unit = {},
)

@Composable
internal fun WaveThemesDialog(
    state: WaveThemesUiState,
    actions: WaveThemesActions,
    onDismiss: () -> Unit,
) {
    val recent = state.recentThematicWaves.take(3)
    val recentSeeds = recent.map { it.seeds }.toSet()
    val personalStations = state.personalWaveStations.filterNot { it.seeds in recentSeeds }
    val artistWaves = state.suggestedWaveArtists
    val currentTrackCandidate = state.currentWaveTrackCandidate
    val categories = state.waveCategories
    val listState = rememberLazyListState()

    var searchQuery by remember { mutableStateOf("") }
    var aiPrompt by remember { mutableStateOf("") }
    var isAiDailyWavesExpanded by remember { mutableStateOf(false) }
    var showAllGenres by remember { mutableStateOf(false) }
    var selectedGenreFamilyId by remember { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current

    val selectedByCategory = remember { mutableStateMapOf<String, WaveThemeOption>() }
    LaunchedEffect(Unit) {
        if (state.personalWaveStations.isEmpty() && state.canLoadCatalog) {
            actions.onLoadCatalog(false)
        }
    }
    LaunchedEffect(state.isAiWaveReady, state.isAiDailyWavesEnabled) {
        if (state.isAiWaveReady && state.isAiDailyWavesEnabled && state.aiDailyWaves.isEmpty()) {
            actions.onLoadAiDailyWaves(false)
        }
    }
    LaunchedEffect(state.currentWaveSeeds, categories) {
        if (selectedByCategory.isEmpty() && state.currentWaveSeeds.isNotEmpty()) {
            val activeSeedSet = state.currentWaveSeeds.toSet()
            for (cat in categories) {
                val match = cat.items.firstOrNull { opt -> opt.seeds.all { it in activeSeedSet } }
                if (match != null) selectedByCategory[cat.id] = match
            }
        }
    }

    val trimmedQuery = searchQuery.trim()
    val isSearching = trimmedQuery.isNotEmpty()
    LaunchedEffect(trimmedQuery) {
        if (trimmedQuery.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val coreGenreSeeds = remember { WaveManager.ALL_STYLE_PRESETS.flatMap { it.seeds } }
    val prioritizedGenres = remember(categories, state.genreAffinity) {
        val rawGenres = categories.firstOrNull { it.id == "genre" }?.items.orEmpty()
        WaveCatalogOrganizer.prioritizeGenres(rawGenres, state.genreAffinity, coreGenreSeeds)
    }
    val genreFamilies = remember(prioritizedGenres) {
        WaveCatalogOrganizer.groupGenresByFamily(prioritizedGenres)
    }
    LaunchedEffect(genreFamilies) {
        if (selectedGenreFamilyId != null && genreFamilies.none { it.id == selectedGenreFamilyId }) {
            selectedGenreFamilyId = null
        }
    }

    val visibleRecent = remember(recent, trimmedQuery, state.isYouTubeEnabled) {
        val allowed = if (state.isYouTubeEnabled) {
            recent
        } else {
            recent.filter { resolveWaveEngineSource(it.seeds) != WaveEngineSource.OUR_YOUTUBE }
        }
        if (!isSearching) allowed else allowed.filter { WaveCatalogOrganizer.matchesQuery(it, trimmedQuery) }
    }
    val visiblePersonalStations = remember(personalStations, trimmedQuery) {
        if (!isSearching) personalStations else filterAndRankOptions(personalStations, trimmedQuery)
    }
    val visibleArtistWaves = remember(artistWaves, trimmedQuery) {
        if (!isSearching) artistWaves else filterAndRankOptions(artistWaves, trimmedQuery)
    }
    val showPersonalRow = !isSearching || WaveCatalogOrganizer.matchScore(
        title = "Персональная",
        subtitle = "Под ваш вкус",
        seeds = listOf("personal", "user:onyourwave"),
        query = trimmedQuery
    ) > 0
    val visibleCurrentTrack = currentTrackCandidate?.takeIf {
        (state.isYouTubeEnabled || resolveWaveEngineSource(it.seeds) != WaveEngineSource.OUR_YOUTUBE) &&
            (!isSearching || WaveCatalogOrganizer.matchesQuery(it, trimmedQuery))
    }
    val ourWaveOptions = remember(state.isYouTubeEnabled) {
        OurWaveSeeds.PRESETS
            .filter { state.isYouTubeEnabled || resolveWaveEngineSource(it.seeds) != WaveEngineSource.OUR_YOUTUBE }
            .map { preset ->
                WaveThemeOption(
                    id = preset.seeds.first(),
                    title = preset.title,
                    seeds = preset.seeds,
                    categoryId = "our_wave",
                    subtitle = preset.subTitle,
                    isPersonal = true,
                )
            }
    }
    val visibleOurWaveOptions = remember(ourWaveOptions, trimmedQuery) {
        if (trimmedQuery.isEmpty()) ourWaveOptions else filterAndRankOptions(ourWaveOptions, trimmedQuery)
    }

    val visibleNonGenreByCatId = remember(categories, trimmedQuery) {
        categories.filter { it.id != "genre" }.associate { cat ->
            val items = if (!isSearching) cat.items else filterAndRankOptions(cat.items, trimmedQuery)
            cat.id to items
        }
    }
    val matchingGenres = remember(prioritizedGenres, trimmedQuery) {
        if (!isSearching) prioritizedGenres else filterAndRankOptions(prioritizedGenres, trimmedQuery)
    }

    val hasAnySearchResult = !isSearching ||
        showPersonalRow ||
        visibleOurWaveOptions.isNotEmpty() ||
        visibleCurrentTrack != null ||
        visibleRecent.isNotEmpty() ||
        visiblePersonalStations.isNotEmpty() ||
        visibleArtistWaves.isNotEmpty() ||
        visibleNonGenreByCatId.values.any { it.isNotEmpty() } ||
        matchingGenres.isNotEmpty()

    val selectedOptions = remember(categories, selectedByCategory.toMap()) {
        WaveTitleFormatter.sortOptionsSemantically(categories.mapNotNull { selectedByCategory[it.id] })
    }
    val combinedSeeds = remember(selectedOptions) {
        selectedOptions.flatMap { it.seeds }.distinct()
    }
    val combinedTitle = remember(selectedOptions) {
        selectedOptions.joinToString(" • ") { it.title }
    }

    val hasYandexCatalogSearch = categories.isNotEmpty() || personalStations.isNotEmpty() || artistWaves.isNotEmpty() || isSearching
    val voiceInput = rememberAiVoiceInput(
        hasCloudStt = state.hasAiCloudStt,
        transcribeWav = actions.onTranscribeVoicePrompt,
        onResult = { recognized ->
            val clean = recognized.trim()
            if (clean.isNotEmpty()) {
                aiPrompt = if (aiPrompt.isBlank()) clean else "${aiPrompt.trimEnd()} $clean"
            }
        },
        onRecordingStateChanged = actions.onVoiceRecordingChanged,
    )

    BackHandler(onBack = onDismiss)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 540.dp
            val isShortWindow = maxHeight < 520.dp
            Card(
                modifier = Modifier
                    .padding(if (isShortWindow) 6.dp else 10.dp)
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = 700.dp)
                    .fillMaxHeight(if (isShortWindow) 0.98f else 0.92f),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(Modifier.fillMaxSize().padding(if (compact || isShortWindow) 10.dp else 14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Настройка волны",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (state.isWaveCatalogLoading) {
                            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        } else {
                            IconButton(
                                onClick = { actions.onLoadCatalog(true) },
                                modifier = Modifier.size(36.dp).pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Icon(Icons.Filled.Refresh, "Обновить подборки волны", modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp).pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Filled.Close, "Закрыть")
                        }
                    }
                    Spacer(Modifier.height(4.dp))

                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        LazyColumn(
                            Modifier.fillMaxSize().padding(end = 6.dp),
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (isSearching) {
                                item(key = "yandex_search_bar", contentType = "search_bar") {
                                    WaveThemesSearchBar(
                                        query = searchQuery,
                                        onQueryChange = { searchQuery = it },
                                        onClear = { searchQuery = "" },
                                        modifier = Modifier.padding(top = 0.dp),
                                    )
                                }
                            } else {
                                item(key = "subtitle") {
                                    Text(
                                        "Запустите готовый поток или соберите свой из фильтров",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (state.isWaveMode) {
                                    item(key = "active_wave") {
                                        val activeWaveName = remember(state.currentWaveTitle, state.currentWaveSeeds, categories) {
                                            if (state.currentWaveSeeds.isEmpty()) {
                                                "Персональная"
                                            } else {
                                                WaveTitleFormatter.format(state.currentWaveTitle, state.currentWaveSeeds, categories)
                                                    .compactTitle
                                                    .ifBlank { state.currentWaveTitle?.takeIf { it.isNotBlank() } ?: "Персональная" }
                                            }
                                        }
                                        ActiveWaveBanner(
                                            title = activeWaveName,
                                            source = state.activeWaveSource,
                                            isFallback = state.isWaveFallback,
                                            isLoading = state.isWaveLoading,
                                            compact = compact,
                                        )
                                    }
                                }
                                if (state.isAiWaveReady) {
                                    item(key = "ai_prompt") {
                                        AiWavePromptBox(
                                            prompt = aiPrompt,
                                            onPromptChange = { aiPrompt = it },
                                            isPlanning = state.isAiPlanningWave,
                                            requestFocusOnMount = state.initialFocusAiPrompt,
                                            voiceInput = voiceInput,
                                            onSubmit = { text ->
                                                actions.onStartAiPromptWave(text)
                                                onDismiss()
                                            },
                                        )
                                    }
                                }
                                if (state.isAiWaveReady && state.isAiDailyWavesEnabled) {
                                    item(key = "ai_daily_header") {
                                        AiDailyWaveHeader(
                                            expanded = isAiDailyWavesExpanded,
                                            count = state.aiDailyWaves.size,
                                            isLoading = state.isAiDailyWavesLoading,
                                            onToggleExpanded = {
                                                focusManager.clearFocus()
                                                isAiDailyWavesExpanded = !isAiDailyWavesExpanded
                                            },
                                            onRefresh = { actions.onLoadAiDailyWaves(true) },
                                        )
                                    }
                                    if (isAiDailyWavesExpanded) {
                                        if (state.aiDailyWaves.isNotEmpty()) {
                                            items(state.aiDailyWaves, key = { "ai_daily_${it.id}_${it.title}" }) { card ->
                                                val isCardActive = state.isWaveMode &&
                                                    state.activeWaveSource == WaveEngineSource.OUR_AI &&
                                                    state.currentWaveTitle == card.title
                                                AiDailyWaveRow(
                                                    card = card,
                                                    isActive = isCardActive,
                                                    compact = compact,
                                                    onSelect = {
                                                        actions.onStartAiDailyWave(card)
                                                        onDismiss()
                                                    },
                                                )
                                            }
                                        } else if (state.isAiDailyWavesLoading) {
                                            item(key = "ai_daily_loading") {
                                                Text(
                                                    text = "Подбираю ИИ-волны дня…",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                                )
                                            }
                                        } else if (!state.aiDailyWavesError.isNullOrBlank()) {
                                            item(key = "ai_daily_err") {
                                                Text(
                                                    text = state.aiDailyWavesError,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (!hasAnySearchResult) {
                                item(key = "empty_search") {
                                    WaveEmptySearchState(
                                        query = trimmedQuery,
                                        onReset = { searchQuery = "" }
                                    )
                                }
                            } else {

                                if (visibleOurWaveOptions.isNotEmpty()) {
                                    item(key = "our_wave_header") {
                                        WaveThemesHeading(
                                            if (state.isYouTubeEnabled) "Наша Волна · YouTube и диск" else "Офлайн-волна · диск"
                                        )
                                    }
                                    items(visibleOurWaveOptions, key = { "our_${it.id}" }) { option ->
                                        val preset = ThematicWavePreset(option.title, option.seeds, option.subtitle)
                                        val isSelected = state.isWaveMode && state.currentWaveSeeds == option.seeds
                                        WaveThemeItem(
                                            title = option.title,
                                            subtitle = option.subtitle,
                                            source = if (isSelected) state.activeWaveSource else resolveWaveEngineSource(option.seeds),
                                            isFallback = isSelected && state.isWaveFallback,
                                            compact = compact,
                                            theme = preset,
                                            isWaveMode = state.isWaveMode,
                                            currentWaveSeeds = state.currentWaveSeeds,
                                            isWaveLoading = state.isWaveLoading,
                                            onSelect = {
                                                actions.onStartThematicWave(option.title, option.seeds)
                                                onDismiss()
                                            },
                                        )
                                    }
                                    if (!isSearching && !state.isAiWaveReady) {
                                        item(key = "ai_setup_hint") {
                                            AiWaveSetupHintRow(
                                                onOpenSettings = {
                                                    onDismiss()
                                                    actions.onOpenAiWaveSettings()
                                                },
                                            )
                                        }
                                    }
                                }

                                if (showPersonalRow || visibleCurrentTrack != null) {
                                    item(key = "yandex_wave_header") { WaveThemesHeading("Яндекс Музыка") }
                                }

                                if (showPersonalRow) {
                                    item(key = "personal") {
                                        WaveThemeItem(
                                            title = "Персональная",
                                            subtitle = "Под ваш вкус",
                                            source = WaveEngineSource.YANDEX,
                                            compact = compact,
                                            theme = null,
                                            isWaveMode = state.isWaveMode,
                                            currentWaveSeeds = state.currentWaveSeeds,
                                            isWaveLoading = state.isWaveLoading,
                                            onSelect = {
                                                actions.onSelectWaveTheme(null)
                                                onDismiss()
                                            },
                                        )
                                    }
                                }

                                if (visibleCurrentTrack != null) {
                                    item(key = "current_track_wave") {
                                        val trackTheme = ThematicWavePreset(
                                            visibleCurrentTrack.title,
                                            visibleCurrentTrack.seeds,
                                            visibleCurrentTrack.subtitle
                                        )
                                        val isSelected = state.isWaveMode && state.currentWaveSeeds == visibleCurrentTrack.seeds
                                        WaveThemeItem(
                                            title = visibleCurrentTrack.title,
                                            subtitle = visibleCurrentTrack.subtitle,
                                            source = if (isSelected) state.activeWaveSource else resolveWaveEngineSource(visibleCurrentTrack.seeds),
                                            isFallback = isSelected && state.isWaveFallback,
                                            compact = compact,
                                            theme = trackTheme,
                                            isWaveMode = state.isWaveMode,
                                            currentWaveSeeds = state.currentWaveSeeds,
                                            isWaveLoading = state.isWaveLoading,
                                            onSelect = {
                                                actions.onSelectWaveTheme(trackTheme)
                                                onDismiss()
                                            },
                                        )
                                    }
                                }

                                if (visibleRecent.isNotEmpty()) {
                                    item(key = "recent_header") { WaveThemesHeading("Недавно слушали") }
                                    items(visibleRecent, key = { "recent_${it.seeds.joinToString()}" }) { theme ->
                                        val display = WaveTitleFormatter.format(theme.title, theme.seeds, categories)
                                        val isSelected = state.isWaveMode && state.currentWaveSeeds == theme.seeds
                                        WaveThemeItem(
                                            title = display.compactTitle,
                                            subtitle = display.fullTitle.takeIf { display.tags.size > 1 },
                                            source = if (isSelected) state.activeWaveSource else resolveWaveEngineSource(theme.seeds),
                                            isFallback = isSelected && state.isWaveFallback,
                                            compact = compact,
                                            theme = theme,
                                            isWaveMode = state.isWaveMode,
                                            currentWaveSeeds = state.currentWaveSeeds,
                                            isWaveLoading = state.isWaveLoading,
                                            onSelect = {
                                                actions.onSelectWaveTheme(theme)
                                                onDismiss()
                                            },
                                        )
                                    }
                                }

                                if (!isSearching && hasYandexCatalogSearch) {
                                    item(key = "yandex_search_bar", contentType = "search_bar") {
                                        WaveThemesSearchBar(
                                            query = searchQuery,
                                            onQueryChange = { searchQuery = it },
                                            onClear = { searchQuery = "" },
                                            modifier = Modifier.padding(top = 6.dp),
                                        )
                                    }
                                }

                                if (visiblePersonalStations.isNotEmpty()) {
                                    item(key = "dashboard_header") { WaveThemesHeading("Подобрано для вас") }
                                    item(key = "dashboard_chips") {
                                        WaveOptionFlowRow(
                                            options = visiblePersonalStations,
                                            icon = Icons.Filled.AutoAwesome,
                                            isWaveLoading = state.isWaveLoading,
                                            isSelected = { state.isWaveMode && state.currentWaveSeeds == it.seeds },
                                            onOptionClick = { station ->
                                                actions.onStartThematicWave(station.title, station.seeds)
                                                onDismiss()
                                            }
                                        )
                                    }
                                }

                                if (visibleArtistWaves.isNotEmpty()) {
                                    item(key = "artists_header") { WaveThemesHeading("По вашим артистам") }
                                    item(key = "artists_chips") {
                                        WaveOptionFlowRow(
                                            options = visibleArtistWaves,
                                            icon = Icons.Filled.Person,
                                            isWaveLoading = state.isWaveLoading,
                                            isSelected = { state.isWaveMode && state.currentWaveSeeds == it.seeds },
                                            onOptionClick = { artistWave ->
                                                actions.onStartThematicWave(artistWave.title, artistWave.seeds)
                                                onDismiss()
                                            }
                                        )
                                    }
                                }

                                categories.forEach { category ->
                                    if (category.id == "genre") {
                                        waveGenreSection(
                                            category = category,
                                            prioritizedGenres = prioritizedGenres,
                                            matchingGenres = matchingGenres,
                                            genreFamilies = genreFamilies,
                                            selectedGenre = selectedByCategory["genre"],
                                            isSearching = isSearching,
                                            showAllGenres = showAllGenres,
                                            selectedFamilyId = selectedGenreFamilyId,
                                            isWaveLoading = state.isWaveLoading,
                                            onToggleOption = { option ->
                                                toggleCategoryOption(selectedByCategory, category.id, option)
                                            },
                                            onSetShowAll = { showAllGenres = it },
                                            onSelectFamily = { selectedGenreFamilyId = it }
                                        )
                                    } else {
                                        val items = visibleNonGenreByCatId[category.id].orEmpty()
                                        if (items.isNotEmpty()) {
                                            item(key = "cat_header_${category.id}") {
                                                WaveThemesHeading(category.title)
                                            }
                                            item(key = "cat_chips_${category.id}") {
                                                val activeInCategory = selectedByCategory[category.id]
                                                WaveOptionFlowRow(
                                                    options = items,
                                                    isWaveLoading = state.isWaveLoading,
                                                    isSelected = { activeInCategory?.id == it.id },
                                                    onOptionClick = { option ->
                                                        toggleCategoryOption(selectedByCategory, category.id, option)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        PlatformScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                    }

                    AnimatedVisibility(visible = combinedSeeds.isNotEmpty()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                val isWideBar = maxWidth >= 460.dp
                                val chipsRow: @Composable (Modifier) -> Unit = { rowModifier ->
                                    val chipsScrollState = rememberScrollState()
                                    val fadeRight = chipsScrollState.canScrollForward
                                    Row(
                                        modifier = rowModifier
                                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                            .drawWithContent {
                                                drawContent()
                                                if (fadeRight) {
                                                    val fadeWidthPx = 24.dp.toPx().coerceAtMost(size.width * 0.35f)
                                                    val startX = (size.width - fadeWidthPx).coerceAtLeast(0f)
                                                    drawRect(
                                                        brush = Brush.horizontalGradient(
                                                            colors = listOf(Color.Black, Color.Transparent),
                                                            startX = startX,
                                                            endX = size.width,
                                                        ),
                                                        blendMode = BlendMode.DstIn,
                                                    )
                                                }
                                            }
                                            .horizontalScroll(chipsScrollState),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        selectedOptions.forEach { option ->
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                                border = BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                                ),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable(role = Role.Button) {
                                                        val mapKey = selectedByCategory.entries
                                                            .firstOrNull { it.value.id == option.id }
                                                            ?.key
                                                            ?: option.categoryId
                                                        selectedByCategory.remove(mapKey)
                                                    }
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Text(
                                                        text = option.title,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Icon(
                                                        Icons.Filled.Close,
                                                        contentDescription = "Убрать фильтр",
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(12.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val clearButton: @Composable () -> Unit = {
                                    TextButton(
                                        onClick = { selectedByCategory.clear() },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        modifier = Modifier.height(34.dp).pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Icon(
                                            Icons.Filled.Clear,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "Сбросить",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }

                                val startButton: @Composable () -> Unit = {
                                    Button(
                                        onClick = {
                                            actions.onStartThematicWave(combinedTitle, combinedSeeds)
                                            onDismiss()
                                        },
                                        enabled = !state.isWaveLoading,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        modifier = Modifier.height(34.dp).pointerHoverIcon(PointerIcon.Hand)
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Запустить", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                    }
                                }

                                if (isWideBar) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        chipsRow(Modifier.weight(1f))
                                        clearButton()
                                        startButton()
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        chipsRow(Modifier.fillMaxWidth())
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            clearButton()
                                            startButton()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun filterAndRankOptions(options: List<WaveThemeOption>, query: String): List<WaveThemeOption> {
    if (query.isBlank()) return options
    return options.withIndex()
        .mapNotNull { indexed ->
            val score = WaveCatalogOrganizer.matchScore(indexed.value, query)
            if (score > 0) Triple(score, indexed.index, indexed.value) else null
        }
        .sortedWith(compareByDescending<Triple<Int, Int, WaveThemeOption>> { it.first }.thenBy { it.second })
        .map { it.third }
}

private fun toggleCategoryOption(
    selectedByCategory: MutableMap<String, WaveThemeOption>,
    categoryId: String,
    option: WaveThemeOption
) {
    if (selectedByCategory[categoryId]?.id == option.id) {
        selectedByCategory.remove(categoryId)
    } else {
        selectedByCategory[categoryId] = option
    }
}

private fun LazyListScope.waveGenreSection(
    category: WaveThemeCategory,
    prioritizedGenres: List<WaveThemeOption>,
    matchingGenres: List<WaveThemeOption>,
    genreFamilies: List<WaveGenreFamilyGroup>,
    selectedGenre: WaveThemeOption?,
    isSearching: Boolean,
    showAllGenres: Boolean,
    selectedFamilyId: String?,
    isWaveLoading: Boolean,
    onToggleOption: (WaveThemeOption) -> Unit,
    onSetShowAll: (Boolean) -> Unit,
    onSelectFamily: (String?) -> Unit
) {
    if (isSearching) {
        if (matchingGenres.isEmpty()) return
        item(key = "cat_header_genre_search") {
            WaveThemesHeading("${category.title} (${matchingGenres.size})")
        }
        item(key = "cat_chips_genre_search") {
            WaveOptionFlowRow(
                options = matchingGenres,
                isWaveLoading = isWaveLoading,
                isSelected = { selectedGenre?.id == it.id },
                onOptionClick = onToggleOption
            )
        }
        return
    }

    if (prioritizedGenres.isEmpty()) return

    if (!showAllGenres) {
        val collapsed = WaveCatalogOrganizer.buildCollapsedGenres(
            prioritizedItems = prioritizedGenres,
            selectedOption = selectedGenre,
            limit = WaveCatalogOrganizer.DEFAULT_COLLAPSED_GENRE_LIMIT
        )
        val hiddenCount = (prioritizedGenres.size - collapsed.size).coerceAtLeast(0)
        item(key = "cat_header_genre") {
            WaveThemesHeading(category.title)
        }
        item(key = "cat_chips_genre_collapsed") {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                collapsed.forEach { option ->
                    WaveQuickActionChip(
                        title = option.title,
                        selected = selectedGenre?.id == option.id,
                        enabled = !isWaveLoading,
                        onClick = { onToggleOption(option) }
                    )
                }
                if (hiddenCount > 0) {
                    WaveQuickActionChip(
                        title = "Все жанры (+$hiddenCount)",
                        selected = false,
                        enabled = true,
                        icon = Icons.Filled.KeyboardArrowDown,
                        emphasize = true,
                        onClick = { onSetShowAll(true) }
                    )
                }
            }
        }
    } else {
        item(key = "cat_header_genre_expanded") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "${category.title} (${prioritizedGenres.size})",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    onClick = {
                        onSetShowAll(false)
                        onSelectFamily(null)
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            "Свернуть",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (genreFamilies.size > 1) {
            item(key = "genre_family_tabs") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WaveQuickActionChip(
                        title = "Все",
                        selected = selectedFamilyId == null,
                        enabled = true,
                        onClick = { onSelectFamily(null) }
                    )
                    genreFamilies.forEach { family ->
                        WaveQuickActionChip(
                            title = family.title,
                            selected = selectedFamilyId == family.id,
                            enabled = true,
                            onClick = {
                                onSelectFamily(if (selectedFamilyId == family.id) null else family.id)
                            }
                        )
                    }
                }
            }
        }

        val visibleFamilies = if (selectedFamilyId == null) {
            genreFamilies
        } else {
            genreFamilies.filter { it.id == selectedFamilyId }
        }
        visibleFamilies.forEach { family ->
            if (selectedFamilyId == null && genreFamilies.size > 1) {
                item(key = "genre_family_hdr_${family.id}") {
                    Text(
                        text = "${family.title} (${family.items.size})",
                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            item(key = "genre_family_items_${family.id}") {
                WaveOptionFlowRow(
                    options = family.items,
                    isWaveLoading = isWaveLoading,
                    isSelected = { selectedGenre?.id == it.id },
                    onOptionClick = onToggleOption
                )
            }
        }
    }
}

@Composable
private fun WaveThemesSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val borderColor = if (isFocused || query.isNotEmpty()) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant.copy(alpha = 0.55f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(colors.surfaceContainerLow, RoundedCornerShape(12.dp))
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = "Поиск жанра или темы",
            tint = if (isFocused || query.isNotEmpty()) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.75f),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    "Поиск жанра, темы или артиста…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                interactionSource = interactionSource,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && query.isNotEmpty()) {
                            onClear()
                            true
                        } else {
                            false
                        }
                    }
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Очистить поиск", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun WaveEmptySearchState(query: String, onReset: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(28.dp)
        )
        Text(
            "Ничего не найдено по запросу «$query»",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            "Попробуйте жанр на русском или английском (например: рок, lofi, драм)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        TextButton(
            onClick = onReset,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text("Сбросить поиск")
        }
    }
}

@Composable
private fun WaveOptionFlowRow(
    options: List<WaveThemeOption>,
    isWaveLoading: Boolean,
    isSelected: (WaveThemeOption) -> Boolean,
    icon: ImageVector? = null,
    onOptionClick: (WaveThemeOption) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        options.forEach { option ->
            WaveQuickActionChip(
                title = option.title,
                selected = isSelected(option),
                enabled = !isWaveLoading,
                icon = icon,
                onClick = { onOptionClick(option) }
            )
        }
    }
}

@Composable
private fun WaveThemesHeading(text: String) {
    Text(
        text,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun WaveQuickActionChip(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    icon: ImageVector? = null,
    emphasize: Boolean = false,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val bgColor = when {
        selected -> lerp(colors.surfaceContainerLow, colors.primary, 0.16f)
        emphasize -> lerp(colors.surfaceContainerLow, colors.primary, 0.08f)
        else -> colors.surfaceContainerLow
    }
    val borderColor = when {
        selected -> colors.primary.copy(alpha = 0.65f)
        emphasize -> colors.primary.copy(alpha = 0.4f)
        else -> colors.outlineVariant.copy(alpha = 0.45f)
    }
    val contentColor = when {
        selected || emphasize -> colors.primary
        else -> colors.onSurface
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.heightIn(min = 36.dp).pointerHoverIcon(PointerIcon.Hand)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(14.dp))
            }
            Text(
                text = title,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected || emphasize) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ActiveWaveBanner(
    title: String,
    source: WaveEngineSource,
    isFallback: Boolean = false,
    isLoading: Boolean,
    compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = colors.primary.copy(alpha = 0.09f),
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WaveEqualizerIcon(
                color = colors.primary,
                modifier = Modifier.size(15.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = if (isLoading) "ЗАГРУЗКА ВОЛНЫ" else "СЕЙЧАС ИГРАЕТ",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.sp,
                        lineHeight = 11.sp,
                        letterSpacing = 0.7.sp,
                    ),
                    fontWeight = FontWeight.Bold,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            WaveSourcePill(source = source, emphasized = true, compact = compact, isFallback = isFallback)
        }
    }
}

@Composable
private fun WaveThemeItem(
    title: String,
    subtitle: String? = null,
    source: WaveEngineSource? = null,
    isFallback: Boolean = false,
    compact: Boolean = false,
    theme: ThematicWavePreset?,
    isWaveMode: Boolean,
    currentWaveSeeds: List<String>,
    isWaveLoading: Boolean,
    onSelect: () -> Unit,
) {
    val selected = isWaveMode && currentWaveSeeds == theme?.seeds.orEmpty()
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = !isWaveLoading, role = Role.Button, onClick = onSelect)
            .pointerHoverIcon(PointerIcon.Hand),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.13f) else colors.surfaceVariant.copy(alpha = 0.4f),
        border = if (selected) BorderStroke(1.dp, accent.copy(alpha = 0.35f)) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (subtitle != null) 7.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(
                Icons.Filled.Waves,
                contentDescription = null,
                tint = if (selected) accent else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 18.sp),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (source != null) {
                        WaveSourcePill(source = source, emphasized = selected, compact = compact, isFallback = isFallback)
                    }
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                if (selected) Icons.Filled.Check else Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = if (selected) accent else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

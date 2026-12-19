@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import io.github.audiz.isPlatformPickerSupported
import io.github.audiz.launchDirectoryPicker
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.audiz.YandexCookieService
import io.github.audiz.api.PlusStatus
import io.github.audiz.player.RecentPlaybackHistory
import io.github.audiz.settings.interfaceModes
import kotlin.math.roundToInt

internal enum class SettingsBlock {
    Services,
    Controls,
    RecordToDisk,
    Equalizer,
    Crossfade,
    DownloadQuality,
    Theme,
    Background,
    InterfaceMode,
    SpectrumVisualizer,
    TrackTitleMarquee,
    LyricsTranslation,
    DownloadFolder,
    YandexAccount,
    WaveConnection,
    WaveLoopProtection,
    Storage,
    Support,
    Logs,
    HomeBackgrounds,
    HomeSections,
    HomeFreshSource,
    AiFilter,
    FckCensor,
    Youtube,
    Deezer,
    SoundCloud,
    Spotify,
    RuTracker;

    @Composable
    fun Content(state: SettingsState, actions: SettingsActions) {
        when (this) {
            Services -> ServiceSettings(actions.onServicesChanged)
            Controls -> org.trnx.music.handheld.HandheldSettings()
            RecordToDisk -> RecordToDiskSettings(state, actions)
            Equalizer -> EqualizerSettings(actions)
            Crossfade -> CrossfadeSettings(state, actions)
            DownloadQuality -> DownloadQualitySettings(state, actions)
            Theme -> ThemeSettings(state, actions)
            Background -> BackgroundPatternSettings(state, actions)
            InterfaceMode -> InterfaceModeSettings(state, actions)
            SpectrumVisualizer -> SpectrumVisualizerSettings(state, actions)
            TrackTitleMarquee -> TrackTitleMarqueeSettings(state, actions)
            LyricsTranslation -> LyricsTranslationSettings(state, actions)
            DownloadFolder -> DownloadFolderSettings(state, actions)
            YandexAccount -> YandexAccountSettings(state, actions)
            WaveConnection -> WaveConnectionSettings(state, actions)
            WaveLoopProtection -> WaveLoopProtectionSettings(state, actions)
            Storage -> StorageSettings(state, actions)
            Support -> SupportSettings(actions)
            Logs -> LogsSettings(state, actions)
            AiFilter -> AiFilterSettings(state, actions)
            HomeBackgrounds -> HomeBackgroundsSettings(state, actions)
            HomeSections -> HomeSectionsSettings(state, actions)
            HomeFreshSource -> HomeFreshSourceSettings(state, actions)
            FckCensor -> FckCensorSettings(state, actions)
            Youtube -> {
                if (io.github.audiz.search.SearchSource.YOUTUBE_VIDEO in io.github.audiz.search.MusicServices.enabled)
                    YoutubeEngineSettings()
                if (io.github.audiz.search.SearchSource.YOUTUBE_MUSIC in io.github.audiz.search.MusicServices.enabled)
                    YtmAccountBlock(actions.onYoutubeLogout)
            }
            Deezer -> DeezerAccountBlock()
            SoundCloud -> SoundCloudSettings(actions.onCloudChanged)
            Spotify -> SpotifyAccountBlock()
            RuTracker -> RuTrackerAccountBlock(actions.onRuTrackerReady)
        }
    }
}

@Composable
private fun WaveLoopProtectionSettings(state: SettingsState, actions: SettingsActions) {
    var historyLimit by remember(state.waveLoopHistoryLimit) { mutableFloatStateOf(state.waveLoopHistoryLimit.toFloat()) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Защита от зацикливания", style = MaterialTheme.typography.labelLarge)
            Text(
                "Моя волна пропускает треки, недавно сыгранные в приложении.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = state.waveLoopProtectionEnabled,
            onCheckedChange = actions.onToggleWaveLoopProtection,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }

    Spacer(Modifier.height(12.dp))
    Text("Глубина истории · ${historyLimit.roundToInt()}", style = MaterialTheme.typography.labelLarge)
    Slider(
        value = historyLimit,
        onValueChange = { historyLimit = it },
        onValueChangeFinished = { actions.onSaveWaveLoopHistoryLimit(historyLimit.roundToInt()) },
        valueRange = RecentPlaybackHistory.MIN_TRACKS.toFloat()..RecentPlaybackHistory.MAX_TRACKS.toFloat(),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RecordToDiskSettings(state: SettingsState, actions: SettingsActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Сохранение треков на диск",
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = "Автоматически сохранять воспроизводимые треки в постоянное хранилище",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = state.isRecordToDiskActive,
            onCheckedChange = { actions.onToggleRecordToDisk(it) },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        )
    }
}

@Composable
private fun EqualizerSettings(actions: SettingsActions) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Эквалайзер и срезы частот",
            style = MaterialTheme.typography.labelLarge
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "10 полос, фильтры Low-Cut (HPF) и High-Cut (LPF)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { actions.onOpenEqualizer?.invoke(0) },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    "Эквалайзер",
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            OutlinedButton(
                onClick = { actions.onOpenEqualizer?.invoke(1) },
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f).pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    "Срезы",
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun CrossfadeSettings(state: SettingsState, actions: SettingsActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Плавный переход между треками",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (state.crossfadeSeconds == 0) "Выкл (стык)" else "${state.crossfadeSeconds} сек",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            softWrap = false,
            maxLines = 1
        )
    }
    Spacer(modifier = Modifier.height(2.dp))
    Text(
        text = if (state.crossfadeSeconds == 0) {
            "Умный стык: отрезает тишину в конце трека и переключает мгновенно."
        } else {
            "Радио-сведение: плавное наложение следующего трека за ${state.crossfadeSeconds} сек до конца."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Slider(
        value = state.crossfadeSeconds.toFloat(),
        onValueChange = { actions.onSaveCrossfade(it.roundToInt()) },
        valueRange = 0f..12f,
        steps = 11,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun DownloadQualitySettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Качество звука",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QualityOptionRow(
            selected = state.selectedQuality == "1",
            title = "Оптимальное (рекомендуется)",
            description = "Хороший звук, быстрый старт и заметно меньше трафика и места",
            onClick = { actions.onSaveQuality("1") },
        )
        QualityOptionRow(
            selected = state.selectedQuality == "2",
            title = "Максимальное",
            description = "Выше битрейт, но больше расход трафика и вес файлов; на большинстве наушников разница почти не слышна",
            onClick = { actions.onSaveQuality("2") },
        )
    }
}

@Composable
private fun QualityOptionRow(
    selected: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
        Column(
            modifier = Modifier.weight(1f).padding(start = 4.dp, top = 10.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ThemeSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Тема оформления",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    val themeOptions = listOf(
        "Light" to "Светлая",
        "Dark" to "Тёмная",
        "System" to "Как в системе",
    )
    val activeKey = if (state.appTheme == "Light" || state.appTheme == "Dark") state.appTheme else "System"
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        themeOptions.forEach { (key, title) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .selectable(
                        selected = activeKey == key,
                        onClick = { actions.onSaveTheme(key) },
                        role = Role.RadioButton,
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .heightIn(min = 48.dp)
            ) {
                RadioButton(
                    selected = activeKey == key,
                    onClick = null,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            }
        }
    }
    Text(
        text = "В режиме «Как в системе» приложение автоматически следует светлой или тёмной теме ОС",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(modifier = Modifier.height(12.dp))

    Text(
        text = "Цветовой акцент",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
        text = "Основной цвет кнопок, слайдеров, индикаторов и активных элементов",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(8.dp))
    val selectedAccent = AppAccentColor.fromKey(state.accentColor)
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 420.dp) 6 else 4
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AppAccentColor.entries.chunked(columns).forEach { rowItems ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    rowItems.forEach { accent ->
                        val isSelected = accent == selectedAccent
                        val preview = accent.previewColorWith(tone = state.accentTone, shade = state.accentShade)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { actions.onSaveAccentColor(accent.key) }
                                .pointerHoverIcon(PointerIcon.Hand)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .border(
                                        width = 2.dp,
                                        color = if (isSelected) preview else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .padding(4.dp)
                                    .background(preview, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = if (preview.luminance() > 0.35f) Color.Black.copy(alpha = 0.75f) else Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Text(
                                text = accent.title,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    repeat(columns - rowItems.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
    Spacer(modifier = Modifier.height(6.dp))
    val isDarkScheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    AccentAppearanceTuningBars(
        accent = selectedAccent,
        isDarkScheme = isDarkScheme,
        tone = state.accentTone,
        shade = state.accentShade,
        onToneChange = actions.onChangeAccentTone,
        onShadeChange = actions.onChangeAccentShade,
    )
}

@Composable
private fun BackgroundPatternSettings(state: SettingsState, actions: SettingsActions) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    val image = state.customWallpaper
    val importing = state.isWallpaperImporting
    val selectedPattern = state.backgroundPattern
    val usingPhoto = selectedPattern == BackgroundPattern.CustomImage
    val shape = RoundedCornerShape(10.dp)

    Text("Однотонный фон", style = MaterialTheme.typography.labelLarge)
    Spacer(Modifier.height(6.dp))
    BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
        val columns = when {
            maxWidth >= 488.dp -> 8
            maxWidth >= 232.dp -> 4
            else -> 2
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (choice in AppBackgroundColor.entries) {
                val selected = selectedPattern == BackgroundPattern.Plain && choice == state.backgroundColor
                Column(
                    Modifier.weight(1f).clip(shape)
                        .selectable(selected, enabled = !importing, role = Role.RadioButton) {
                            actions.onSaveBackgroundColor(choice)
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        Modifier.size(38.dp)
                            .background(choice.color(isDark), CircleShape)
                            .border(if (selected) 2.dp else 1.dp,
                                if (selected) colors.primary else colors.outline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = colors.onBackground)
                    }
                    Text(choice.label(isDark), style = MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (image != null) {
            Row(
                Modifier.height(48.dp).clip(shape)
                    .background(colors.surfaceContainer)
                    .border(if (usingPhoto) 2.dp else 1.dp, if (usingPhoto) colors.primary else colors.outline, shape)
                    .selectable(usingPhoto, enabled = !importing, role = Role.RadioButton) {
                        actions.onSaveBackgroundPattern(BackgroundPattern.CustomImage)
                    }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(48.dp, 32.dp).clip(RoundedCornerShape(5.dp))
                    .backgroundPattern(BackgroundPattern.CustomImage, preview = true, image = image))
                Text("Моё фото", style = MaterialTheme.typography.labelLarge)
                if (usingPhoto) Icon(Icons.Filled.Check, null, Modifier.size(18.dp), tint = colors.primary)
            }
        }
        OutlinedButton(
            onClick = actions.onChooseWallpaper, enabled = !importing,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        ) {
            Text(when {
                importing -> "Загрузка изображения…"
                image == null -> "Загрузить своё изображение"
                else -> "Заменить фото"
            }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    state.wallpaperImportError?.let {
        Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall)
    }
    if (usingPhoto && image != null) {
        Spacer(Modifier.height(8.dp))
        Text("Затемнение фото", style = MaterialTheme.typography.labelLarge)
        SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
            val levels = listOf(0, 20, 40, 60, 80)
            levels.forEachIndexed { index, level ->
                SegmentedButton(
                    selected = state.wallpaperDim == level,
                    onClick = { actions.onSaveWallpaperDim(level) },
                    shape = SegmentedButtonDefaults.itemShape(index, levels.size),
                    icon = {},
                    contentPadding = PaddingValues(horizontal = 2.dp),
                ) { Text("$level%", maxLines = 1) }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    Text("Узоры", style = MaterialTheme.typography.labelLarge)
    Spacer(Modifier.height(8.dp))
    BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
        val columns = when {
            maxWidth >= 580.dp -> 4
            maxWidth >= 420.dp -> 3
            else -> 2
        }
        val gap = 8.dp

        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            val patterns = BackgroundPattern.entries.filterNot {
                it == BackgroundPattern.Plain || it == BackgroundPattern.CustomImage
            }
            for (pattern in patterns) {
                val selected = pattern == selectedPattern
                Column(
                    modifier = Modifier.weight(1f)
                        .clip(shape)
                        .border(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) colors.primary else colors.outlineVariant,
                            shape = shape,
                        )
                        .selectable(selected = selected, enabled = !importing, role = Role.RadioButton) { actions.onSaveBackgroundPattern(pattern) }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .padding(5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(60.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.background)
                            .backgroundPattern(pattern, preview = true),
                        contentAlignment = Alignment.TopEnd,
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.padding(4.dp).size(16.dp),
                                tint = colors.primary,
                            )
                        }
                    }
                    Text(
                        text = pattern.title,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val remaining = (columns - patterns.size % columns) % columns
            repeat(remaining) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun InterfaceModeSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Вид интерфейса",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    FlowRow(modifier = Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for ((mode, label) in interfaceModes) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .selectable(
                        selected = state.uiMode == mode,
                        onClick = { actions.onSaveUiMode(mode) },
                        role = Role.RadioButton
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RadioButton(selected = state.uiMode == mode, onClick = null)
                Text(label, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun SpectrumVisualizerSettings(state: SettingsState, actions: SettingsActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Спектроанализатор",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Анимация спектра на обложке трека и индикатор воспроизведения",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = state.isSpectrumVisualizerEnabled,
            onCheckedChange = actions.onToggleSpectrumVisualizer,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        )
    }
}

@Composable
private fun LyricsTranslationSettings(state: SettingsState, actions: SettingsActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Перевод текстов песен",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Кнопка построчного перевода и отображение перевода из двуязычных .lrc",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = state.isLyricsTranslationEnabled,
            onCheckedChange = actions.onToggleLyricsTranslation,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        )
    }
}

@Composable
private fun TrackTitleMarqueeSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Прокрутка названия трека",
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(modifier = Modifier.height(2.dp))
    Text(
        text = "Поведение длинного названия в плеере, если оно не помещается по ширине",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(modifier = Modifier.height(4.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TrackTitleMarqueeMode.entries.forEach { mode ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .selectable(
                        selected = state.trackTitleMarqueeMode == mode,
                        onClick = { actions.onSaveTrackTitleMarqueeMode(mode) },
                        role = Role.RadioButton,
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadioButton(selected = state.trackTitleMarqueeMode == mode, onClick = null)
                Text(
                    text = mode.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DownloadFolderSettings(state: SettingsState, actions: SettingsActions) {
    val scope = rememberCoroutineScope()
    var pathInput by remember(state.musicStoragePath) { mutableStateOf(state.musicStoragePath) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    fun selectFolder(path: String) {
        if (checking) return
        val candidate = path.trim()
        pathInput = candidate
        checking = true
        saved = false
        error = false
        scope.launch {
            try {
                if (withContext(io.github.audiz.DispatcherIO) { io.github.audiz.canWriteMusicFolder(candidate) }) {
                    actions.onSaveMusicPath(candidate)
                    saved = true
                } else {
                    error = true
                }
            } finally {
                checking = false
            }
        }
    }

    OutlinedTextField(
        value = pathInput,
        onValueChange = {
            pathInput = it
            error = false
            saved = false
        },
        enabled = !checking,
        isError = error,
        label = { Text("Папка загрузки") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isPlatformPickerSupported) {
            OutlinedButton(
                enabled = !checking,
                onClick = {
                    launchDirectoryPicker { picked -> if (!picked.isNullOrBlank()) selectFolder(picked) }
                },
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Обзор…")
            }
        }
        if (pathInput.trim() != state.musicStoragePath && pathInput.isNotBlank()) {
            Button(onClick = { selectFolder(pathInput) }, enabled = !checking) {
                Text("Сохранить путь")
            }
        }
    }
    Text(
        when {
            checking -> "Проверяем запись…"
            error -> "Нет доступа для записи. Выберите существующую папку внутри Music. Текущая папка — ${state.musicStoragePath}"
            saved -> "Папка сохранена. Старые файлы останутся на месте."
            else -> "Треки сохраняются по сервисам и исполнителям. Раздачи — в папке Torrent. Старые файлы останутся на месте."
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun YandexAccountSettings(state: SettingsState, actions: SettingsActions) {
    val uriHandler = LocalUriHandler.current

    Text(
        text = "Вход в Яндекс Музыку",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "После входа в браузере скопируйте ссылку из адресной строки и вставьте её сюда. Не передавайте ссылку другим людям.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(6.dp))

    var tokenInput by remember(state.currentAccessToken) {
        mutableStateOf("")
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = { uriHandler.openUri(YandexCookieService.OAUTH_AUTH_URL) },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text(if (state.currentAccessToken.isBlank()) "Войти в браузере" else "Сменить аккаунт в браузере")
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    OutlinedTextField(
        value = tokenInput,
        onValueChange = {
            tokenInput = it
            actions.onClearAuthStatus()
        },
        label = { Text("Ссылка после входа или токен") },
        singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth()
    )

    Spacer(modifier = Modifier.height(6.dp))

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = {
                actions.onSaveToken(tokenInput) { success ->
                    if (success) {
                        tokenInput = ""
                    }
                }
            },
            enabled = tokenInput.isNotBlank(),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text("Подключить аккаунт", maxLines = 1, softWrap = false)
        }

        if (state.authStatusMessage != null) {
            Text(
                text = state.authStatusMessage,
                color = if (state.authStatusMessage.startsWith("✅")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    if (state.currentAccessToken.isNotBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        val badgeColor = when (state.plusStatus) {
            PlusStatus.ACTIVE -> Color(0xFF4CAF50)
            PlusStatus.FULL_TRACKS -> MaterialTheme.colorScheme.primary
            PlusStatus.SIGN_IN_REQUIRED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val (badgeTitle, badgeSubtitle) = when (state.plusStatus) {
            PlusStatus.ACTIVE -> "Яндекс Плюс активен" to null
            PlusStatus.INACTIVE -> "Яндекс Плюс неактивен" to null
            PlusStatus.FULL_TRACKS -> "Доступны полные треки" to "Яндекс не подтвердил статус Плюса."
            PlusStatus.UNKNOWN -> "Статус Плюса неизвестен" to "Яндекс не вернул данные о подписке."
            PlusStatus.SIGN_IN_REQUIRED -> "Нужен повторный вход" to "Войдите в Яндекс Музыку ещё раз."
            PlusStatus.UNAVAILABLE -> "Не удалось проверить Плюс" to "Повторите проверку позже."
            null -> "Проверяем Яндекс Плюс…" to null
        }

        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(
                containerColor = badgeColor.copy(alpha = 0.12f)
            ),
            border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth().wrapContentHeight()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = badgeTitle,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                    )
                    if (badgeSubtitle != null) Text(
                        text = badgeSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { actions.onRefreshPlusSubscription() },
                    enabled = state.plusStatus != null,
                    modifier = Modifier
                        .size(32.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Обновить статус подписки",
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun WaveConnectionSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "🌊 Ynison WebSocket (Моя Волна)",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "Служба реального времени для синхронизации очереди и управления устройствами.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(8.dp))

    FlowRow(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FilledTonalButton(
            onClick = { actions.onFetchYnisonSession() },
            enabled = !state.isFetchingYnison && state.currentAccessToken.isNotBlank(),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text(if (state.isFetchingYnison) "⏳ Подключение..." else "🔄 Запросить Ynison Session")
        }

        if (state.ynisonWaveSessionId != null) {
            SelectionContainer(modifier = Modifier.align(Alignment.CenterVertically)) {
                Text(
                    text = "ID: ${state.ynisonWaveSessionId}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (!state.ynisonError.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth().wrapContentHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("⚠️", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = "Сбой соединения с сервером Ynison",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        text = state.ynisonError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "🛡️ Активирован резервный режим Rotor (Моя Волна продолжает играть без сбоев)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    } else if (state.ynisonWaveSessionId != null && !state.ynisonHost.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Подключено к хосту: ${state.ynisonHost}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StorageSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Управление хранилищем и кешем",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(6.dp))

    var showDeleteAllConfirmation by remember { mutableStateOf(false) }

    FlowRow(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedButton(
            onClick = { actions.onClearPlaylistsCache() },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Очистить кеш плейлистов")
        }

        OutlinedButton(
            onClick = { showDeleteAllConfirmation = true },
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteForever,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Удалить все скачанные треки")
        }
    }

    if (state.storageStatusMessage != null) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = state.storageStatusMessage,
            color = if (state.storageStatusMessage.startsWith("✅")) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
            style = MaterialTheme.typography.bodySmall
        )
    }

    if (showDeleteAllConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirmation = false },
            title = { Text("Удаление всей музыки") },
            text = {
                Text("Будут удалены все аудиофайлы в папке загрузок и её подпапках, включая добавленные вручную. Отменить удаление нельзя.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteAllConfirmation = false
                        actions.onClearAllDownloadedMusic()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Удалить всё")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDeleteAllConfirmation = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
private fun SupportSettings(actions: SettingsActions) {
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Поддержать проект",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Поддержать исходный проект YamSync на GitHub",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        var copiedLink by remember { mutableStateOf(false) }
        var projectOpenFailed by remember { mutableStateOf(false) }
        if (projectOpenFailed) {
            Text("Не удалось открыть браузер. Попробуйте ещё раз.", style = MaterialTheme.typography.bodySmall)
        }

        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        try {
                            uriHandler.openUri(io.github.audiz.support.PROJECT_GITHUB_URL)
                            projectOpenFailed = false
                            actions.onProjectOpened()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            projectOpenFailed = true
                        }
                    },
                    modifier = Modifier.weight(1f).height(40.dp).pointerHoverIcon(PointerIcon.Hand),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.StarBorder,
                        contentDescription = null,
                        tint = Color(0xFFFF922B),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Поставить звезду",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }

                OutlinedIconButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(io.github.audiz.support.PROJECT_GITHUB_URL))
                        copiedLink = true
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(
                        imageVector = if (copiedLink) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        contentDescription = "Скопировать ссылку",
                        tint = if (copiedLink) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LogsSettings(state: SettingsState, actions: SettingsActions) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Отладка и логи",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Просмотр и копирование журнала работы приложения",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        FilledTonalButton(
            onClick = { actions.onOpenLogs?.invoke() },
            modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Description,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Открыть журнал логов", maxLines = 1)
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "Детектор лагов UI (Watchdog)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Записывать в лог стек вызовов потоков при зависаниях интерфейса (>100мс)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.isUiWatchdogActive,
                onCheckedChange = actions.onToggleUiWatchdog,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.primary,
                    checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                    uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }
}

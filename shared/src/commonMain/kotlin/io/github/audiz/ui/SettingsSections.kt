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
import androidx.compose.foundation.selection.toggleable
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
import io.github.audiz.player.VolumeNormalization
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
    VolumeNormalization,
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
    WaveSoundCloud,
    WaveAi,
    Storage,
    Support,
    Logs,
    HomeBackgrounds,
    HomeSections,
    HomeFreshSource,
    Proxy,
    AiFilter,
    FckCensor,
    Youtube,
    Deezer,
    SoundCloud,
    Spotify,
    RuTracker,
    TasteStatistics;

    @Composable
    fun Content(state: SettingsState, actions: SettingsActions) {
        when (this) {
            Services -> ServiceSettings(actions.onServicesChanged)
            Controls -> org.trnx.music.handheld.HandheldSettings()
            RecordToDisk -> RecordToDiskSettings(state, actions)
            Equalizer -> EqualizerSettings(actions)
            VolumeNormalization -> VolumeNormalizationSettings(state, actions)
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
            WaveSoundCloud -> WaveSoundCloudSettings(state, actions)
            WaveAi -> WaveAiSettings(state, actions)
            Storage -> StorageSettings(state, actions)
            Support -> SupportSettings(actions)
            Logs -> LogsSettings(state, actions)
            AiFilter -> AiFilterSettings(state, actions)
            HomeBackgrounds -> HomeBackgroundsSettings(state, actions)
            HomeSections -> HomeSectionsSettings(state, actions)
            HomeFreshSource -> HomeFreshSourceSettings(state, actions)
            FckCensor -> FckCensorSettings(state, actions)
            Youtube -> {
                YoutubeEngineSettings()
                if (io.github.audiz.search.SearchSource.YOUTUBE_MUSIC in io.github.audiz.search.MusicServices.enabled)
                    YtmAccountBlock(actions.onYoutubeLogout)
            }
            Deezer -> DeezerAccountBlock()
            SoundCloud -> SoundCloudSettings(actions.onCloudChanged)
            Spotify -> SpotifyAccountBlock()
            RuTracker -> RuTrackerAccountBlock(actions.onRuTrackerReady)
            Proxy -> ProxyNetworkSettings(state, actions)
            TasteStatistics -> TasteStatisticsContent(
                stats = state.tasteStatistics,
                isLoading = state.isTasteStatisticsLoading,
                isExporting = state.isTasteExporting,
                exportResultPath = state.tasteExportPath,
                exportMessage = state.tasteExportMessage,
                onRefresh = actions.onRefreshTasteStatistics,
                onExport = actions.onExportWaveDiagnostics,
                onPlayTrackList = actions.onPlayTasteTrackList,
                isTrackLiked = actions.isTasteTrackLiked,
            onToggleTrackLike = actions.onToggleTasteTrackLike,
            )
        }
    }
}

@Composable
private fun WaveSoundCloudSettings(state: SettingsState, actions: SettingsActions) {
    val scAvailable = io.github.audiz.search.SearchSource.SOUNDCLOUD in io.github.audiz.search.MusicServices.enabled
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("SoundCloud в «Нашей волне»", style = MaterialTheme.typography.labelLarge)
            Text(
                text = if (scAvailable) {
                    "Добавлять похожие треки SoundCloud в «Для меня» и «Открытия»."
                } else {
                    "Включите SoundCloud в разделе «Сервисы»."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = scAvailable && state.waveSoundCloudEnabled,
            enabled = scAvailable,
            onCheckedChange = actions.onToggleWaveSoundCloud,
            modifier = Modifier.pointerHoverIcon(if (scAvailable) PointerIcon.Hand else PointerIcon.Default),
        )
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
    Column(Modifier.fillMaxWidth()) {
        RecordingSwitch(
            "Сохранение треков на диск", "Сохранять воспроизводимые треки в папку загрузок",
            state.isRecordToDiskActive, actions.onToggleRecordToDisk,
        )
        if (state.isRecordToDiskActive) {
            RecordingSwitch(
                "Только после 80% прослушивания", "Перемотка вперёд не засчитывается",
                state.isRecordOnlyListenedActive, actions.onToggleRecordOnlyListened,
            )
        }
    }
}

@Composable
private fun RecordingSwitch(title: String, description: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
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
private fun VolumeNormalizationSettings(state: SettingsState, actions: SettingsActions) {
    SourceVolumeNormalizationControl(
        title = "Выравнивание громкости YouTube",
        description = "Приводит треки YouTube к единому уровню с мягким лимитером.",
        enabled = state.isYouTubeVolumeNormalizationEnabled,
        onToggle = actions.onToggleYouTubeVolumeNormalization,
        offsetTitle = "Коррекция громкости YouTube",
        offsetDescription = "Подстраивает уровень YouTube под Яндекс Музыку (по умолчанию +${VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB.roundToInt()} дБ). Изменение применяется сразу.",
        offsetDb = state.youtubeLoudnessOffsetDb,
        defaultOffsetDb = VolumeNormalization.DEFAULT_YOUTUBE_OFFSET_DB.toFloat(),
        onSaveOffsetDb = actions.onSaveYouTubeLoudnessOffsetDb,
    )

    Spacer(modifier = Modifier.height(12.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    Spacer(modifier = Modifier.height(12.dp))

    SourceVolumeNormalizationControl(
        title = "Выравнивание громкости Яндекс Музыки",
        description = "Дополнительное выравнивание треков Яндекс Музыки по R128 и ручная поправка уровня.",
        enabled = state.isYandexVolumeNormalizationEnabled,
        onToggle = actions.onToggleYandexVolumeNormalization,
        offsetTitle = "Коррекция громкости Яндекс Музыки",
        offsetDescription = "Ручная поправка уровня для треков Яндекс Музыки (по умолчанию ${VolumeNormalization.DEFAULT_YANDEX_OFFSET_DB.roundToInt()} дБ). Изменение применяется сразу.",
        offsetDb = state.yandexLoudnessOffsetDb,
        defaultOffsetDb = VolumeNormalization.DEFAULT_YANDEX_OFFSET_DB.toFloat(),
        onSaveOffsetDb = actions.onSaveYandexLoudnessOffsetDb,
    )
}

@Composable
private fun SourceVolumeNormalizationControl(
    title: String,
    description: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    offsetTitle: String,
    offsetDescription: String,
    offsetDb: Float,
    defaultOffsetDb: Float,
    onSaveOffsetDb: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(
                value = enabled,
                role = Role.Switch,
                onValueChange = onToggle,
            ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }

    if (enabled) {
        val roundedOffset = offsetDb.roundToInt()
        val formattedOffset = when {
            roundedOffset > 0 -> "+$roundedOffset дБ"
            roundedOffset < 0 -> "−${-roundedOffset} дБ"
            else -> "0 дБ"
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = offsetTitle,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (roundedOffset != defaultOffsetDb.roundToInt()) {
                Text(
                    text = "Сброс",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSaveOffsetDb(defaultOffsetDb) }
                        .pointerHoverIcon(PointerIcon.Hand)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = formattedOffset,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                softWrap = false,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = offsetDescription,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = roundedOffset.toFloat(),
            onValueChange = { onSaveOffsetDb(it.roundToInt().toFloat()) },
            valueRange = VolumeNormalization.MIN_LOUDNESS_OFFSET_DB.toFloat()..VolumeNormalization.MAX_LOUDNESS_OFFSET_DB.toFloat(),
            steps = (VolumeNormalization.MAX_LOUDNESS_OFFSET_DB - VolumeNormalization.MIN_LOUDNESS_OFFSET_DB).roundToInt() - 1,
            modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
        )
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
internal fun QualityOptionRow(
    selected: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.padding(12.dp),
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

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
    RuTracker;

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
            Proxy -> ProxyNetworkSettings(state, actions)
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
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(
                value = state.isVolumeNormalizationEnabled,
                role = Role.Switch,
                onValueChange = actions.onToggleVolumeNormalization,
            ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Нормализация громкости", style = MaterialTheme.typography.labelLarge)
            Text(
                "Выравнивает громкость при воспроизведении, если для трека известен уровень громкости.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = state.isVolumeNormalizationEnabled, onCheckedChange = null)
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

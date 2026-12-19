@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import io.github.audiz.settings.interfaceModes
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
import io.github.audiz.player.RecentPlaybackHistory
import kotlin.math.roundToInt


@Composable
internal fun ThemeSettings(state: SettingsState, actions: SettingsActions) {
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
internal fun BackgroundPatternSettings(state: SettingsState, actions: SettingsActions) {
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
internal fun InterfaceModeSettings(state: SettingsState, actions: SettingsActions) {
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
internal fun SpectrumVisualizerSettings(state: SettingsState, actions: SettingsActions) {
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
internal fun LyricsTranslationSettings(state: SettingsState, actions: SettingsActions) {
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
internal fun TrackTitleMarqueeSettings(state: SettingsState, actions: SettingsActions) {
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

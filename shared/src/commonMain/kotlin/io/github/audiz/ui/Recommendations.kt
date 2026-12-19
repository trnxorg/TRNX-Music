package io.github.audiz.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Equalizer
import io.github.audiz.wave.OurWaveSeeds
import io.github.audiz.models.ThematicWavePreset
import io.github.audiz.search.MusicServices
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.window.DialogProperties
import org.trnx.music.handheld.HandheldDialogInput
import org.trnx.music.handheld.handheldFocusGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.audiz.SearchViewModel
import io.github.audiz.search.HomeMix
import io.github.audiz.soundcloud.CloudMixKind
import io.github.audiz.search.SearchSource
import org.jetbrains.compose.resources.painterResource
import org.trnx.music.handheld.HandheldTrackActions
import org.trnx.music.handheld.handheldTrackMenu

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecommendationGrid(
    viewModel: SearchViewModel,
    cards: List<HomeMix>,
    onOpenThemes: () -> Unit,
    onAccount: (SearchSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rec = viewModel.recommendations
    rec.picker?.let { picker ->
        val close = { rec.cancel() }
        androidx.compose.ui.window.Dialog(onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            HandheldDialogInput(onBack = close)
            Box(Modifier.fillMaxSize().padding(10.dp), contentAlignment = Alignment.Center) {
                Card(Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(max = 700.dp).fillMaxHeight(0.92f),
                    shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxSize().padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Подборки · ${picker.mix.source.label}", Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            IconButton(onClick = close, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Filled.Close, "Закрыть")
                            }
                        }
                        LazyColumn(Modifier.fillMaxSize().handheldFocusGroup(active = true),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (picker.mix == HomeMix.CLOUD && (picker.error != null || rec.loading == HomeMix.CLOUD)) {
                                item {
                                    if (rec.loading == HomeMix.CLOUD) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                    }
                                    picker.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (picker.error != null && picker.mix.signedIn(false)) {
                                            TextButton(onClick = { rec.load(picker.mix, picker.preview, choose = true) }) {
                                                Text("Повторить")
                                            }
                                        }
                                        TextButton(onClick = {
                                            close()
                                            onAccount(SearchSource.SOUNDCLOUD)
                                        }) { Text("Аккаунт SoundCloud") }
                                    }
                                }
                            }
                            if (picker.showDefault) {
                                item {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        WaveQuickActionChip(picker.mix.title, picker.selected == null, true,
                                            icon = Icons.Filled.PlayArrow, onClick = { rec.choose(null) })
                                        WaveQuickActionChip("Треки", false, true,
                                            onClick = { viewModel.openHomeMix(picker.mix, preview = true) })
                                    }
                                }
                            }
                            picker.items.groupBy { it.group }.forEach { (heading, choices) ->
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (heading != null) WaveThemesHeading(
                                            if (heading == CloudMixKind.RELATED.heading) "По треку" else heading)
                                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            choices.forEach { option ->
                                                WaveQuickActionChip(option.title, picker.selected == option.id, true,
                                                    onClick = { rec.choose(option) })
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
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OurWaveRow(viewModel)
        cards.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { mix ->
                    key(mix) { MixCard(viewModel, mix, onAccount, onOpenThemes, Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun OurWaveRow(vm: SearchViewModel) {
    val presets = OurWaveSeeds.PRESETS.filter {
        if (OurWaveSeeds.OFFLINE in it.seeds) SearchSource.LOCAL in MusicServices.current
        else SearchSource.YOUTUBE_MUSIC in MusicServices.current ||
            (SearchSource.DEEZER in MusicServices.current && io.github.audiz.fckcensor.DeezerGateway.isLoggedIn) ||
            (vm.waveSoundCloudEnabled && SearchSource.SOUNDCLOUD in MusicServices.enabled)
    }
    val aiReady = vm.isAiWaveReady
    if (presets.isEmpty() && !aiReady) return
    if (aiReady) {
        var showAi by remember { mutableStateOf(false) }
        if (showAi) AiWaveDialog(vm) { showAi = false }
        OurWaveMenu(vm, presets) { showAi = true }
    } else {
        OurWaveMenu(vm, presets, null)
    }
}

@Composable
private fun OurWaveMenu(vm: SearchViewModel, presets: List<ThematicWavePreset>, openAi: (() -> Unit)?) {
    var expanded by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val close = { expanded = false }
    val selected = presets.firstOrNull { it.seeds == vm.currentWaveSeeds }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                .clip(shape).background(if (focused) colors.primaryContainer else colors.surfaceContainer)
                .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clickable(role = Role.Button, onClickLabel = "Выбрать режим") { expanded = true }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if ((openAi != null && vm.isAiPlanningWave) || vm.waveManager.isStartingOurWave || (vm.isWaveLoading && vm.waveManager.isOurWaveActive))
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Equalizer, null, Modifier.size(18.dp), tint = colors.primary)
            Text("Наша волна", Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (vm.waveManager.isWaveFallback) {
                WaveSourcePill(vm.waveManager.activeWaveSource, isFallback = true)
            } else {
                val aiSelected = openAi != null && OurWaveSeeds.isAiWaveSeeds(vm.currentWaveSeeds)
                val label = if (aiSelected) "ИИ-волна" else (selected ?: presets.firstOrNull())?.title ?: "ИИ-волна"
                Text(label, fontSize = 12.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(20.dp))
        }
        if (expanded) {
            DropdownMenu(expanded = true, onDismissRequest = close, modifier = Modifier.handheldTrackMenu(close)) {
                if (openAi != null) {
                    DropdownMenuItem(
                        text = { Text("ИИ-волна", fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Filled.Equalizer, null, tint = colors.primary) },
                        enabled = !vm.isWaveLoading,
                        onClick = { close(); openAi() },
                    )
                }
                presets.forEach { preset ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(preset.title, fontWeight = FontWeight.SemiBold)
                                preset.subTitle?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        },
                        leadingIcon = { Icon(Icons.Filled.PlayArrow, null, tint = colors.primary) },
                        enabled = !vm.isWaveLoading,
                        onClick = {
                            close()
                            vm.selectWaveTheme(preset)
                        },
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MixCard(
    vm: SearchViewModel, mix: HomeMix, onAccount: (SearchSource) -> Unit, onOpenThemes: () -> Unit, modifier: Modifier,
) {
    val wave = mix == HomeMix.WAVE
    val menu = remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    HandheldTrackActions(focused, menu)
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val busy = if (wave) vm.isWaveLoading && !vm.waveManager.isOurWaveActive && !vm.waveManager.isStartingOurWave else vm.recommendations.loading == mix
    val theme = if (wave && !vm.waveManager.isOurWaveActive && vm.currentWaveSeeds.isNotEmpty()) vm.currentWaveDisplay?.compactTitle else null
    val title = vm.recommendations.title(mix)
    fun select(choice: HomeMix, preview: Boolean = false, choose: Boolean = false) {
        menu.value = false
        if (!choice.signedIn(vm.currentAccessToken.isNotBlank())) onAccount(choice.source)
        else if (wave) vm.playHomeWave()
        else if (choose) vm.recommendations.load(choice, preview, choose = true)
        else vm.openHomeMix(choice, preview)
    }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 54.dp)
                .clip(shape).background(if (focused) colors.primaryContainer.copy(alpha = 0.6f) else colors.surfaceContainer)
                .then(if (focused) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .combinedClickable(
                    role = Role.Button, onClick = { select(mix) },
                    onLongClickLabel = if (wave) "Выбрать тему" else "Выбрать подборку",
                    onLongClick = { menu.value = true },
                ).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val tint = colors.onSurfaceVariant
                if (busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                else Image(painterResource(mix.source.monoLogo), null, Modifier.size(16.dp))
                Text(mix.source.label, fontSize = 10.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium,
                    color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(theme?.takeIf { it.isNotBlank() } ?: when (title) {
                "Рекомендации для вас" -> "Рекомендации"
                "Микс новых релизов" -> "Новые релизы"
                else -> title
            }, fontWeight = FontWeight.Bold,
                fontSize = 13.sp, lineHeight = 17.sp, color = colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (menu.value && wave) {
            LaunchedEffect(Unit) {
                menu.value = false
                onOpenThemes()
            }
        } else if (menu.value && (mix == HomeMix.CLOUD || mix == HomeMix.SUPER)) {
            LaunchedEffect(mix) { select(mix, choose = true) }
        } else if (menu.value) {
            val close = { menu.value = false }
            DropdownMenu(expanded = true, onDismissRequest = close, modifier = Modifier.handheldTrackMenu(close)) {
                DropdownMenuItem(text = { Text("Треки · $title") }, onClick = { select(mix, preview = true) })
                DropdownMenuItem(text = { Text("Аккаунт") }, onClick = { close(); onAccount(mix.source) })
            }
        }
    }
}

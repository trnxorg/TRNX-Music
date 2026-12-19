package io.github.audiz.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Equalizer
import io.github.audiz.wave.OurWaveSeeds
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
        val source = if (OurWaveSeeds.OFFLINE in it.seeds) SearchSource.LOCAL else SearchSource.YOUTUBE_MUSIC
        source in MusicServices.current
    }
    if (presets.isEmpty()) return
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
            if (vm.waveManager.isStartingOurWave || (vm.isWaveLoading && vm.waveManager.isOurWaveActive))
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Filled.Equalizer, null, Modifier.size(18.dp), tint = colors.primary)
            Text("Наша волна", Modifier.weight(1f), fontSize = 14.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((selected ?: presets.first()).title, fontSize = 12.sp, color = colors.onSurfaceVariant)
            Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(20.dp))
        }
        if (expanded) {
            DropdownMenu(expanded = true, onDismissRequest = close, modifier = Modifier.handheldTrackMenu(close)) {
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

@Composable
internal fun SoundCloudShelf(vm: SearchViewModel, onAccount: (SearchSource) -> Unit, modifier: Modifier = Modifier) {
    val rec = vm.recommendations
    val current = rec.shelfMix
    val tracks = rec.shelfTracks
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(SearchSource.SOUNDCLOUD.monoLogo), null, Modifier.size(18.dp))
            Text("SoundCloud", Modifier.weight(1f).padding(start = 6.dp),
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (current != null) {
                TextButton(onClick = { vm.showMix(current, tracks, null) }) { Text("Все") }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(HomeMix.WEEKLY, HomeMix.DAILY).forEach { mix ->
                val busy = rec.loading == mix
                OutlinedButton(
                    onClick = {
                        when {
                            !mix.signedIn(false) -> onAccount(mix.source)
                            current == mix -> vm.showMix(mix, tracks, null)
                            else -> rec.load(mix, preview = true, shelf = true)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (current == mix) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) {
                    if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Text(mix.title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (current != null) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth >= 460.dp
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tracks.take(3).forEach { track ->
                        HomeReleaseMiniCard(track.title, track.artists.joinToString { it.name }, track.coverUri,
                            compact, { vm.showMix(current, tracks, track) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

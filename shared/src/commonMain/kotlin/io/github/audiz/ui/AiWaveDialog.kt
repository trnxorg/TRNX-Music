package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.audiz.SearchViewModel
import io.github.audiz.wave.ai.rememberAiVoiceInput
import org.trnx.music.handheld.HandheldDialogInput
import org.trnx.music.handheld.handheldFocusGroup

@Composable
internal fun AiWaveDialog(vm: SearchViewModel, close: () -> Unit) {
    var prompt by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(false) }
    var resume by remember { mutableStateOf(false) }
    val voice = rememberAiVoiceInput(
        hasCloudStt = vm.hasAiCloudStt,
        transcribeWav = vm::transcribeVoicePromptWav,
        onResult = { prompt = it },
        onRecordingStateChanged = { recording ->
            if (recording && vm.playerIsPlaying && !vm.playerIsPaused) {
                resume = true
                vm.togglePlayPause()
            } else if (!recording && resume) {
                resume = false
                if (vm.playerIsPlaying && vm.playerIsPaused) vm.togglePlayPause()
            }
        },
    )
    val closeFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        HandheldDialogInput(onBack = close)
        Box(Modifier.fillMaxSize().imePadding().padding(10.dp), contentAlignment = Alignment.Center) {
            Card(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("ИИ-волна", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = close, modifier = Modifier.focusRequester(closeFocus)) {
                            Icon(Icons.Filled.Close, "Закрыть")
                        }
                    }
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f, fill = false).handheldFocusGroup(active = true),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        item {
                            AiWavePromptBox(prompt, { prompt = it }, vm.isAiPlanningWave, closeFocus, voice) {
                                vm.startAiPromptWave(it)
                                close()
                            }
                        }
                        if (vm.aiWaveSettings.enableDailyWaves) {
                            item {
                                AiDailyWaveHeader(expanded, vm.aiDailyWaves.size, vm.isAiDailyWavesLoading,
                                    onToggleExpanded = {
                                        expanded = !expanded
                                        if (expanded) vm.loadAiDailyWaves()
                                    },
                                    onRefresh = {
                                        expanded = true
                                        vm.loadAiDailyWaves(forceRefresh = true)
                                    },
                                )
                            }
                            if (expanded) {
                                vm.aiDailyWavesError?.let { error ->
                                    item { Text(error, color = MaterialTheme.colorScheme.error) }
                                }
                                val cards = vm.aiDailyWaves
                                items(cards.size) { i ->
                                    val card = cards[i]
                                    AiDailyWaveRow(card, vm.waveManager.activeAiWaveContext?.title == card.title,
                                        compact = true) {
                                        vm.startAiDailyWave(card)
                                        close()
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

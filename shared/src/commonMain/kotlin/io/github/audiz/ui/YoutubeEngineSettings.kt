package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.selectableGroup
import io.github.audiz.AppConfigKeys
import io.github.audiz.saveAppConfig
import io.github.audiz.fckcensor.YoutubePlayback
import io.github.audiz.fckcensor.YoutubeEngines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun YoutubeEngineSettings() {
    val engine = YoutubeEngines.installed ?: return
    val scope = rememberCoroutineScope()
    var playback by remember { mutableStateOf(YoutubeEngines.playback) }
    fun setMode(value: YoutubePlayback) {
        if (playback == value) return
        saveAppConfig(AppConfigKeys.YOUTUBE_PLAYBACK, value.name)
        YoutubeEngines.playback = value
        playback = value
    }
    var version by remember { mutableStateOf(engine.version) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Воспроизведение YouTube и YouTube Music", style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            QualityOptionRow(playback == YoutubePlayback.AUTO, "Авто",
                "Сначала прямой поток. Если он недоступен, пробуем yt-dlp.") { setMode(YoutubePlayback.AUTO) }
            QualityOptionRow(playback == YoutubePlayback.FAST, "Быстрый старт",
                "Только прямой поток. Если он недоступен, трек не запустится.") { setMode(YoutubePlayback.FAST) }
            QualityOptionRow(playback == YoutubePlayback.QUALITY, "Максимальное качество",
                "Сравниваем дорожки по битрейту. Запуск может занять больше времени.") { setMode(YoutubePlayback.QUALITY) }
        }
        Text("При скачивании всегда выбирается доступная дорожка с наибольшим битрейтом.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(enabled = !busy, onClick = {
            busy = true
            message = ""
            scope.launch {
                try {
                    version = engine.update()
                    message = "Установлена версия $version"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: "Не удалось обновить yt-dlp"
                } finally { busy = false }
            }
        }) { Text(if (busy) "Проверка обновления…" else "Обновить yt-dlp · $version") }
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
    }
}

@Composable
internal fun YoutubeRetryDialog(onUpdate: () -> Unit) {
    val question by io.github.audiz.fckcensor.YoutubeRecovery.prompt.collectAsState()
    val pending = question ?: return
    DisposableEffect(pending) {
        onDispose { pending.answer(false) }
    }
    AlertDialog(
        onDismissRequest = { pending.answer(false) },
        title = { Text("YouTube · " + pending.operation) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(pending.reason, maxLines = 3)
                Text("Повторить поиск в YouTube Music?",
                    style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            Button(onClick = { pending.answer(true) }) { Text("В YouTube Music") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { pending.answer(false) }) { Text("Отмена") }
                TextButton(onClick = {
                    pending.answer(false)
                    onUpdate()
                }) { Text("К обновлению") }
            }
        },
    )
}

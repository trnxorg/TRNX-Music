package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.audiz.fckcensor.YoutubeEngines
import io.github.audiz.fckcensor.YtmFallback
import io.github.audiz.saveAppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun YoutubeEngineSettings() {
    val engine = YoutubeEngines.installed ?: return
    val scope = rememberCoroutineScope()
    var builtin by remember { mutableStateOf(YoutubeEngines.useBuiltinAudio) }
    var version by remember { mutableStateOf(engine.version) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Воспроизведение и скачивание", style = MaterialTheme.typography.titleMedium)
        Text("Поиск видео — yt-dlp. Каталог YouTube Music — InnerTube. Этот выбор влияет только на аудио.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("yt-dlp", "Клиент YouTube").forEachIndexed { index, label ->
                SegmentedButton(selected = builtin == (index == 1), enabled = !busy,
                    shape = SegmentedButtonDefaults.itemShape(index, 2), onClick = {
                        if (builtin != (index == 1)) {
                            builtin = index == 1
                            YoutubeEngines.useBuiltinAudio = builtin
                            saveAppConfig("trnx_youtube_engine", if (builtin) "builtin" else "ytdlp")
                            YtmFallback.clearResolvedAudio()
                            message = "Изменение применяется к следующему запросу"
                        }
                    }) { Text(label) }
            }
        }
        Text(
            if (builtin) "Клиент использует InnerTube. Для обработки подписи ссылки он может обращаться к сервису PipePipe."
            else "yt-dlp выбирает лучшую доступную дорожку M4A. Первый запуск может занять несколько секунд.",
            style = MaterialTheme.typography.bodySmall,
        )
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
                Text(if (pending.operation == "Поиск") "Повторить запрос в YouTube Music? В выдаче будут только музыкальные записи."
                     else "Попробовать клиент YouTube один раз? Выбор в настройках сохранится.",
                    style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            Button(onClick = { pending.answer(true) }) { Text(if (pending.operation == "Поиск") "В YouTube Music" else "Попробовать") }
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

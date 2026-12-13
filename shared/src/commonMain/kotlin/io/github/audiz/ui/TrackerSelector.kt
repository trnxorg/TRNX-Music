package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.audiz.torrent.Trackers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TrackerSelector(direct: Boolean, quality: String, onTracker: (Boolean, String) -> Unit) {
    Column {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Открытые", "RuTracker").forEachIndexed { index, text ->
                SegmentedButton(
                    selected = direct == (index == 1),
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    onClick = { if (direct != (index == 1)) onTracker(index == 1, quality) },
                ) { Text(text) }
            }
        }
        if (direct) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("all" to "Все", "lossless" to "Lossless", "lossy" to "Lossy").forEach { (key, label) ->
                    FilterChip(
                        selected = quality == key,
                        onClick = { if (quality != key) onTracker(true, key) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun RuTrackerAccountBlock(onReady: () -> Unit) {
    val tracker = Trackers.direct ?: return
    val scope = rememberCoroutineScope()
    var login by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var signedIn by remember { mutableStateOf(tracker.hasSession()) }
    var message by remember { mutableStateOf("") }

    fun runAction(signOut: Boolean) {
        if (checking) return
        checking = true
        message = ""
        scope.launch {
            try {
                if (signOut) {
                    tracker.logout()
                    message = "Выполнен выход из RuTracker"
                } else {
                    val username = tracker.verify()
                    message = "Подключён аккаунт $username"
                    onReady()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: io.github.audiz.torrent.TrackerLoginRequired) {
                message = "Сайт не подтвердил вход. Откройте форум и пройдите проверку."
            } catch (_: Exception) {
                message = "Не удалось связаться с RuTracker. Проверьте подключение и повторите."
            } finally {
                signedIn = tracker.hasSession()
                checking = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Для поиска по форуму войдите на rutracker.org. Если сайт покажет проверку, пройдите её и нажмите «Готово».",
            style = MaterialTheme.typography.bodyMedium)
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (signedIn) {
            Button(enabled = !checking, onClick = { runAction(false) }) { Text("Проверить вход") }
        }
        Button(enabled = !checking, onClick = { login = true }) {
            Text(if (signedIn) "Открыть форум" else "Войти в RuTracker")
        }
        if (signedIn) {
            TextButton(enabled = !checking, onClick = { runAction(true) }) { Text("Выйти из RuTracker") }
        }
        Text("Для открытых трекеров и magnet-ссылок вход не нужен.", style = MaterialTheme.typography.bodySmall)
    }

    if (login) {
        WebLoginDialog(WebLoginTarget.RUTRACKER, onResult = {
            login = false
            runAction(false)
        }, onDismiss = { login = false })
    }
}

package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.audiz.soundcloud.SoundCloud
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SoundCloudSettings() {
    val client = SoundCloud.client ?: return
    var signedIn by remember { mutableStateOf(client.hasSession()) }
    var login by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun verify() {
        checking = true
        scope.launch {
            try {
                message = "Выполнен вход · ${client.account()}"
                SoundCloud.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Не удалось подтвердить вход"
            } finally {
                signedIn = client.hasSession()
                checking = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Поиск работает без входа. Для воспроизведения выбирается лучшее доступное качество, с Go+ — до 256 кбит/с AAC.",
            style = MaterialTheme.typography.bodyMedium)
        Text("После входа можно скачать оригинал, если автор разрешил загрузку. Также можно сохранить полную незащищённую дорожку AAC или MP3. Лайки остаются на устройстве.",
            style = MaterialTheme.typography.bodyMedium)
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!signedIn) {
            Button(enabled = !checking, onClick = { login = true }) { Text("Войти в SoundCloud") }
        } else {
            Button(enabled = !checking, onClick = { verify() }) { Text("Проверить вход") }
            TextButton(enabled = !checking, onClick = {
                client.logout()
                signedIn = client.hasSession()
                message = if (signedIn) "Не удалось выйти из аккаунта" else "Выполнен выход из SoundCloud"
            }) { Text("Выйти из SoundCloud") }
        }
    }
    if (login) WebLoginDialog(WebLoginTarget.SOUNDCLOUD, onResult = {
        login = false
        verify()
    }, onDismiss = { login = false })
}

@Composable
internal fun CloudDownloadDialog(viewModel: io.github.audiz.SearchViewModel) {
    val track = viewModel.cloudDownload ?: return
    val id = SoundCloud.selected(track.id)
    val label = SoundCloud.row("sc:$id")?.exportFormat?.label
    val close = { viewModel.chooseCloudDownload(null) }
    androidx.compose.ui.window.Dialog(onDismissRequest = close) {
        org.trnx.music.handheld.HandheldDialogInput(onBack = close)
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Button({ viewModel.chooseCloudDownload(io.github.audiz.soundcloud.CloudSave.ORIGINAL) },
                    Modifier.fillMaxWidth()) { Text("Оригинал автора") }
                OutlinedButton({ viewModel.chooseCloudDownload(io.github.audiz.soundcloud.CloudSave.STREAM) },
                    Modifier.fillMaxWidth()) { Text(label ?: "Аудиодорожка") }
                TextButton(close, Modifier.fillMaxWidth()) { Text("Отмена") }
            }
        }
    }
}

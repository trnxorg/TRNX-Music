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
internal fun SoundCloudSettings(onSessionChanged: () -> Unit) {
    val client = SoundCloud.client ?: return
    var browserSession by remember { mutableStateOf(client.hasBrowserSession()) }
    var signedIn by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun verify() {
        if (checking) return
        checking = true
        message = ""
        scope.launch {
            try {
                message = "Выполнен вход · ${client.account()}"
                signedIn = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                signedIn = false
                message = e.message ?: "Не удалось подтвердить вход"
            } finally {
                browserSession = client.hasBrowserSession()
                checking = false
            }
        }
    }
    LaunchedEffect(client) {
        if (browserSession) verify()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Поиск работает без входа. Для воспроизведения выбирается лучшее доступное качество, с Go+ — до 256 кбит/с AAC.",
            style = MaterialTheme.typography.bodyMedium)
        Text("После входа можно скачать оригинал, если автор разрешил загрузку. Также можно сохранить полную незащищённую дорожку AAC или MP3. Лайки остаются на устройстве.",
            style = MaterialTheme.typography.bodyMedium)
        if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium)
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!checking) {
            if (browserSession) {
                Button(onClick = { verify() }) { Text("Проверить вход") }
            }
            if (!signedIn) {
                Button(onClick = { login = true }) {
                    Text(if (browserSession) "Открыть SoundCloud" else "Войти в SoundCloud")
                }
            }
            if (browserSession) {
                TextButton(onClick = {
                    client.logout()
                    onSessionChanged()
                    browserSession = client.hasBrowserSession()
                    signedIn = false
                    message = if (browserSession) "Не удалось выйти из аккаунта" else "Выполнен выход из SoundCloud"
                }) { Text("Выйти из SoundCloud") }
            }
        }
    }
    if (login) WebLoginDialog(WebLoginTarget.SOUNDCLOUD, onResult = {
        login = false
        SoundCloud.clear()
        onSessionChanged()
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

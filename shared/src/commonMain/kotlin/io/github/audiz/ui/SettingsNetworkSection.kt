@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.network.ProxyScope
import io.github.audiz.network.ProxySettings
import io.github.audiz.network.ProxyTestResult
import io.github.audiz.network.ProxyType
import io.github.audiz.network.parseProxyInput

@Composable
internal fun ProxyNetworkSettings(state: SettingsState, actions: SettingsActions) {
    val saved = state.proxySettings
    var enabled by remember(saved) { mutableStateOf(saved.enabled) }
    var type by remember(saved) { mutableStateOf(saved.type) }
    var scope by remember(saved) { mutableStateOf(saved.scope) }
    var host by remember(saved) { mutableStateOf(saved.host) }
    var portText by remember(saved) { mutableStateOf(saved.port.toString()) }
    var username by remember(saved) { mutableStateOf(saved.username) }
    var password by remember(saved) { mutableStateOf(saved.password) }
    var showPassword by remember { mutableStateOf(false) }

    val parsedPort = portText.trim().toIntOrNull()
    val isPortValid = parsedPort != null && parsedPort in 1..65535

    fun buildDraft(): ProxySettings = ProxySettings(
        enabled = enabled,
        type = type,
        host = host.trim(),
        port = parsedPort?.coerceIn(1, 65535) ?: when (type) {
            ProxyType.HTTP -> ProxySettings.DEFAULT_HTTP_PORT
            ProxyType.SOCKS5 -> ProxySettings.DEFAULT_SOCKS_PORT
        },
        username = if (type == ProxyType.HTTP) username.trim() else "",
        password = if (type == ProxyType.HTTP) password else "",
        scope = scope,
    )

    val isHostValid = buildDraft().isConfigured
    val hasChanges = buildDraft().normalized() != saved.normalized() ||
        (enabled && !isPortValid)

    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Прокси для музыки",
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Если выключено, используется системная сеть и VPN устройства",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { checked ->
                enabled = checked
                if (!checked) {
                    actions.onSaveProxySettings(saved.copy(enabled = false))
                } else if (isPortValid) {
                    val draft = buildDraft().copy(enabled = true)
                    if (draft.isConfigured) actions.onSaveProxySettings(draft)
                }
            },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }

    if (enabled) {
        Spacer(Modifier.height(12.dp))

        Text(
            "Веб-вход, Spotify, торренты и обновление yt-dlp используют системную сеть.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text("Область действия", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = scope == ProxyScope.EXTERNAL_ONLY,
                onClick = { scope = ProxyScope.EXTERNAL_ONLY },
                label = { Text("Внешние сервисы", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
            FilterChip(
                selected = scope == ProxyScope.ALL,
                onClick = { scope = ProxyScope.ALL },
                label = { Text("Включая Яндекс", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (scope == ProxyScope.EXTERNAL_ONLY) {
                "Поиск и аудио YouTube, YouTube Music, Deezer и SoundCloud."
            } else {
                "Поиск и аудио YouTube, YouTube Music, Deezer, SoundCloud и Яндекс Музыки."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))
        Text("Протокол", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = type == ProxyType.HTTP,
                onClick = {
                    val prevDefault = type == ProxyType.SOCKS5 && portText == ProxySettings.DEFAULT_SOCKS_PORT.toString()
                    type = ProxyType.HTTP
                    if (prevDefault) portText = ProxySettings.DEFAULT_HTTP_PORT.toString()
                },
                label = { Text("HTTP", maxLines = 1, softWrap = false) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
            FilterChip(
                selected = type == ProxyType.SOCKS5,
                onClick = {
                    val prevDefault = type == ProxyType.HTTP && portText == ProxySettings.DEFAULT_HTTP_PORT.toString()
                    type = ProxyType.SOCKS5
                    if (prevDefault) portText = ProxySettings.DEFAULT_SOCKS_PORT.toString()
                },
                label = { Text("SOCKS5", maxLines = 1, softWrap = false) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
        }

        Spacer(Modifier.height(12.dp))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 380.dp
            val onHostChange: (String) -> Unit = { input ->
                val hasSchemeOrAtOrPort = input.contains("://") || input.contains('@') || input.startsWith('[') ||
                    (input.contains(':') && !input.startsWith('['))
                val parsed = if (hasSchemeOrAtOrPort) parseProxyInput(input) else null
                if (parsed != null && (parsed.type != null || parsed.port != null || parsed.username != null)) {
                    parsed.type?.let { type = it }
                    host = parsed.host
                    parsed.port?.let { portText = it.toString() }
                    username = parsed.username.orEmpty()
                    password = parsed.password.orEmpty()
                } else {
                    host = input
                }
            }

            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NavigableTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text("Хост (или URL прокси)") },
                        placeholder = { Text("127.0.0.1 или socks5://host:1080", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        isError = !isHostValid,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    NavigableTextField(
                        value = portText,
                        onValueChange = { value -> portText = value.filter { it.isDigit() }.take(5) },
                        label = { Text("Порт") },
                        singleLine = true,
                        isError = !isPortValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NavigableTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text("Хост (или URL прокси)") },
                        placeholder = { Text("127.0.0.1 или socks5://host:1080", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        isError = !isHostValid,
                        modifier = Modifier.weight(0.72f),
                    )
                    NavigableTextField(
                        value = portText,
                        onValueChange = { value -> portText = value.filter { it.isDigit() }.take(5) },
                        label = { Text("Порт") },
                        singleLine = true,
                        isError = !isPortValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.28f),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        if (type == ProxyType.SOCKS5) {
            Text("SOCKS5 поддерживается без логина и пароля.", style = MaterialTheme.typography.bodySmall)
        } else BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 380.dp
            val passwordTrailing: @Composable () -> Unit = {
                IconButton(
                    onClick = { showPassword = !showPassword },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(
                        imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (showPassword) "Скрыть пароль" else "Показать пароль",
                    )
                }
            }

            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NavigableTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Логин (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    NavigableTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Пароль (необязательно)") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = passwordTrailing,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NavigableTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Логин (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    NavigableTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Пароль (необязательно)") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = passwordTrailing,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (enabled) {
            Button(
                onClick = { actions.onSaveProxySettings(buildDraft()) },
                enabled = hasChanges && isHostValid && isPortValid,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Сохранить", maxLines = 1, softWrap = false)
            }
        }
        OutlinedButton(
            onClick = { actions.onTestProxyConnection(buildDraft()) },
            enabled = !state.isTestingProxy && (!enabled || (isHostValid && isPortValid)),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        ) {
            if (state.isTestingProxy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(Icons.Filled.NetworkCheck, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (state.isTestingProxy) "Проверка..." else "Проверить YouTube",
                maxLines = 1,
                softWrap = false,
            )
        }
    }

    if (io.github.audiz.search.SearchSource.YOUTUBE_MUSIC in io.github.audiz.search.MusicServices.enabled) {
        OutlinedButton(
            onClick = { actions.onTestYouTubeRadio(buildDraft()) },
            enabled = !state.isTestingYouTubeRadio && (!enabled || (isHostValid && isPortValid)),
        ) {
            Text(if (state.isTestingYouTubeRadio) "Проверка радио…" else "Проверить радио YouTube")
        }
        state.youTubeRadioTestResult?.let { ProxyCheckResult("Радио YouTube", it) }
    }
    state.proxyTestResult?.let { ProxyCheckResult("YouTube", it) }
}

@Composable
private fun ProxyCheckResult(label: String, result: ProxyTestResult) {
        Spacer(Modifier.height(10.dp))
        val (isOk, text) = when (result) {
            is ProxyTestResult.Success -> {
                val route = if (result.viaProxy) "через прокси" else "напрямую"
                true to "$label · $route · ${result.latencyMs} мс"
            }
            is ProxyTestResult.Failure -> false to result.message
        }
        val tint = if (isOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = if (isOk) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = tint,
            )
        }
    }

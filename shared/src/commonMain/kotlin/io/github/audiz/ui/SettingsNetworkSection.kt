@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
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
    var poTokenUrl by remember(saved) { mutableStateOf(saved.poTokenProviderUrl) }
    var youtubeCookies by remember(saved) { mutableStateOf(saved.youtubeCookies) }
    var showPassword by remember { mutableStateOf(false) }
    var showYoutubeCookies by remember { mutableStateOf(false) }

    val parsedPort = portText.trim().toIntOrNull()
    val isPortValid = parsedPort != null && parsedPort in 1..65535
    val isHostValid = !enabled || host.isNotBlank()

    fun buildDraft(): ProxySettings = ProxySettings(
        enabled = enabled,
        type = type,
        host = host.trim(),
        port = parsedPort?.coerceIn(1, 65535) ?: when (type) {
            ProxyType.HTTP -> ProxySettings.DEFAULT_HTTP_PORT
            ProxyType.SOCKS5 -> ProxySettings.DEFAULT_SOCKS_PORT
        },
        username = username.trim(),
        password = password,
        scope = scope,
        poTokenProviderUrl = poTokenUrl.trim().trimEnd('/'),
        youtubeCookies = youtubeCookies.trim(),
    )

    val hasChanges = buildDraft().normalized() != saved.normalized() ||
        (enabled && !isPortValid)

    ExternalSourceToggleRow(
        title = "YouTube Music",
        subtitle = "Поиск, Наша Волна, новые релизы и свежие треки. На слабом устройстве загрузка треков может притормаживать и работать не быстро.",
        checked = state.isYouTubeEnabled,
        onCheckedChange = actions.onToggleYouTube,
    )
    Spacer(Modifier.height(4.dp))
    ExternalSourceToggleRow(
        title = "SoundCloud",
        subtitle = "Поиск треков в SoundCloud",
        checked = state.isSoundCloudEnabled,
        onCheckedChange = actions.onToggleSoundCloud,
    )

    HorizontalDivider(
        modifier = Modifier.padding(vertical = 10.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )

    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "Прокси для внешних источников",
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
                    actions.onSaveProxySettings(buildDraft().copy(enabled = false))
                } else if (host.isNotBlank() && isPortValid) {
                    actions.onSaveProxySettings(buildDraft().copy(enabled = true))
                }
            },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }

    if (enabled) {
        Spacer(Modifier.height(12.dp))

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
                label = { Text("Только внешние источники", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
            FilterChip(
                selected = scope == ProxyScope.ALL,
                onClick = { scope = ProxyScope.ALL },
                label = { Text("Весь трафик", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (scope == ProxyScope.EXTERNAL_ONLY) {
                "Яндекс Музыка продолжает работать напрямую, через прокси идут только внешние источники."
            } else {
                "Через прокси пойдут и внешние источники, и запросы к Яндекс Музыке."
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
                label = { Text("HTTP / HTTPS", maxLines = 1, softWrap = false) },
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
                val hasSchemeOrAtOrPort = input.contains("://") || input.contains('@') ||
                    (input.contains(':') && !input.startsWith('['))
                val parsed = if (hasSchemeOrAtOrPort) parseProxyInput(input) else null
                if (parsed != null && (parsed.type != null || parsed.port != null || parsed.username != null)) {
                    parsed.type?.let { type = it }
                    host = parsed.host
                    parsed.port?.let { portText = it.toString() }
                    parsed.username?.let { username = it }
                    parsed.password?.let { password = it }
                } else {
                    host = input
                }
            }

            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text("Хост (или URL прокси)") },
                        placeholder = { Text("127.0.0.1 или socks5://host:1080", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        isError = !isHostValid,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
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
                    OutlinedTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text("Хост (или URL прокси)") },
                        placeholder = { Text("127.0.0.1 или socks5://host:1080", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        isError = !isHostValid,
                        modifier = Modifier.weight(0.72f),
                    )
                    OutlinedTextField(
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
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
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
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Логин (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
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
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Логин (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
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

    if (state.isYouTubeEnabled) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = poTokenUrl,
            onValueChange = { poTokenUrl = it },
            label = { Text("PO Token сервер для YouTube (необязательно)") },
            placeholder = { Text("http://127.0.0.1:4416", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "URL сервиса bgutil-ytdlp-pot-provider для обхода ограничения 1 МБ на YouTube (Desktop, Android, iOS).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = youtubeCookies,
            onValueChange = { youtubeCookies = it },
            label = { Text("YouTube Cookies (необязательно)") },
            placeholder = {
                Text(
                    "SAPISID=...; __Secure-3PAPISID=... или cookies.txt",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = !showYoutubeCookies,
            maxLines = if (showYoutubeCookies) 4 else 1,
            visualTransformation = if (showYoutubeCookies) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (youtubeCookies.isNotEmpty()) {
                        IconButton(
                            onClick = { youtubeCookies = "" },
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(Icons.Filled.Clear, contentDescription = "Очистить")
                        }
                    }
                    IconButton(
                        onClick = { showYoutubeCookies = !showYoutubeCookies },
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Icon(
                            imageVector = if (showYoutubeCookies) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showYoutubeCookies) "Скрыть" else "Показать",
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Помогает при ошибке «Войдите в аккаунт, чтобы подтвердить, что вы не бот» на прокси. Рекомендуется использовать отдельный тестовый аккаунт Google, а не основной. Поддерживается строка Cookie из браузера или содержимое cookies.txt (Netscape). При пустом поле запросы идут анонимно.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (enabled || hasChanges || state.isSoundCloudEnabled) {
        Spacer(Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (enabled || hasChanges) {
                Button(
                    onClick = { actions.onSaveProxySettings(buildDraft()) },
                    enabled = hasChanges && isHostValid && (!enabled || isPortValid),
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Сохранить", maxLines = 1, softWrap = false)
                }
            }
            if (state.isSoundCloudEnabled) {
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
                        text = if (state.isTestingProxy) "Проверка..." else "Проверить SoundCloud",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }

    state.proxyTestResult?.let { result ->
        Spacer(Modifier.height(10.dp))
        val (isOk, text) = when (result) {
            is ProxyTestResult.Success -> {
                val route = if (result.viaProxy) "через прокси" else "напрямую"
                true to "SoundCloud доступен $route · ${result.latencyMs} мс"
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
}

@Composable
private fun ExternalSourceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        )
    }
}

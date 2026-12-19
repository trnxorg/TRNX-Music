package io.github.audiz.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.audiz.AppConfigKeys
import io.github.audiz.currentTimeMillis
import io.github.audiz.saveAppConfig
import io.github.audiz.fckcensor.DeezerGateway
import io.github.audiz.fckcensor.FckCensorControl
import io.github.audiz.fckcensor.YtmCatalog
import io.github.audiz.fckcensor.YtmDeviceAuth
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun FckCensorSettings(state: SettingsState, actions: SettingsActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Версии треков", style = MaterialTheme.typography.titleMedium)
        Text(
            "Автозамена только по ID трека Яндекса. Поиск на YouTube — вручную через «Другие версии» в плеере. Выбранная версия имеет приоритет.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(Modifier.selectableGroup()) {
            FckCensorControl.entries.forEach { control ->
                val selected = state.fckCensorControl == control
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { actions.onSaveFckCensorControl(control) }
                        .pointerHoverIcon(PointerIcon.Hand),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Column(Modifier.weight(1f)) {
                        Text(control.title, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            control.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = actions.onProbeFckSources,
                enabled = !state.fckProbeInProgress,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(Icons.Filled.Search, contentDescription = null)
                Spacer(Modifier.padding(2.dp))
                Text(if (state.fckProbeInProgress) "Проверка…" else "Проверить поиск")
            }
            OutlinedButton(
                onClick = actions.onResetFckMatchCache,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.padding(2.dp))
                Text("Сбросить кэш подбора")
            }
        }
        state.fckSourcesStatus?.let { status ->
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (state.fckRecentReplacements.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text("Замены за сеанс", style = MaterialTheme.typography.labelLarge)
            Column(
                Modifier
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                state.fckRecentReplacements.forEach { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }

    }
}

/**
 * Deezer-аккаунт: вход по ARL-токену открывает ПОЛНЫЕ треки с Deezer
 * (для треков каталога Deezer это источник по умолчанию). Без входа —
 * 30-секундные превью и подбор с внешних источников, как раньше.
 */
@Composable
internal fun DeezerAccountBlock() {
    var manual by remember { mutableStateOf(false) }
    var loggedIn by remember { mutableStateOf(DeezerGateway.isLoggedIn) }
    var userName by remember { mutableStateOf(DeezerGateway.currentUserName) }
    var arl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showWebLogin by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (showWebLogin) {
        WebLoginDialog(
            target = WebLoginTarget.DEEZER,
            onResult = { capturedArl ->
                showWebLogin = false
                scope.launch {
                    busy = true
                    val ok = runCatching { DeezerGateway.loginWithArl(capturedArl) }.getOrDefault(false)
                    busy = false
                    if (ok) {
                        loggedIn = true
                        userName = DeezerGateway.currentUserName
                        error = null
                    } else {
                        error = if (DeezerGateway.lastError?.contains("timeout", ignoreCase = true) == true)
                            "Deezer не ответил вовремя. Проверьте подключение и повторите вход."
                        else "Не удалось подтвердить вход в Deezer. Проверьте подключение и аккаунт."
                    }
                }
            },
            onDismiss = { showWebLogin = false },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Аккаунт Deezer", style = MaterialTheme.typography.titleMedium)
        Text(
            "Без входа доступны фрагменты. Полные треки и качество зависят от доступа аккаунта.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (loggedIn) {
            Text(
                "Вход выполнен: ${userName ?: "аккаунт Deezer"}. Полные треки включены.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedButton(
                onClick = {
                    DeezerGateway.logout()
                    loggedIn = false
                    userName = null
                },
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text("Выйти из Deezer")
            }
        } else {
            Button(
                onClick = { error = null; showWebLogin = true },
                enabled = !busy,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text(if (busy) "Проверка входа…" else "Войти в Deezer")
            }
            Text(
                "Если вход через Google не работает, используйте почту и пароль на странице Deezer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                manual = !manual
                if (!manual) arl = ""
            }) { Text(if (manual) "Скрыть ручной вход" else "Ручной вход") }
            if (manual) {
                OutlinedTextField(
                    value = arl,
                    onValueChange = { arl = it; error = null },
                    label = { Text("ARL-токен") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            val ok = runCatching { DeezerGateway.loginWithArl(arl) }.getOrDefault(false)
                            busy = false
                            if (ok) {
                                loggedIn = true
                                userName = DeezerGateway.currentUserName
                                arl = ""
                            } else {
                                error = "Не удалось войти: токен недействителен или нет сети/VPN"
                            }
                        }
                    },
                    enabled = !busy && arl.isNotBlank(),
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Text(if (busy) "Вход…" else "Войти по токену")
                }
            }
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/**
 * YouTube Music-аккаунт. Три способа входа, по убыванию надёжности:
 * 1) по коду «как на ТВ» (OAuth device flow — без WebView, Google такой
 *    вход не блокирует, токены обновляются сами);
 * 2) через встроенный браузер (Google может отказать — «небезопасный
 *    браузер», на части устройств гарантированно не работает);
 * 3) ручная вставка cookie-строки.
 */
@Composable
internal fun YtmAccountBlock(onLogout: () -> Unit) {
    var manual by remember { mutableStateOf(false) }
    var authorized by remember { mutableStateOf(YtmCatalog.isAuthorized) }
    var cookie by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var showWebLogin by remember { mutableStateOf(false) }
    // Вход по коду (device flow)
    var deviceUserCode by remember { mutableStateOf<String?>(null) }
    var deviceVerifyUrl by remember { mutableStateOf<String?>(null) }
    var deviceBusy by remember { mutableStateOf(false) }
    var deviceJob by remember { mutableStateOf<Job?>(null) }
    // Диагностика поиска
    var diag by remember { mutableStateOf<String?>(null) }
    var diagBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    fun logout() {
        deviceJob?.cancel()
        deviceJob = null
        saveAppConfig(AppConfigKeys.YTM_COOKIE, "")
        saveAppConfig(AppConfigKeys.YTM_ACCESS_TOKEN, "")
        saveAppConfig(AppConfigKeys.YTM_REFRESH_TOKEN, "")
        saveAppConfig(AppConfigKeys.YTM_TOKEN_EXPIRES_AT, "")
        io.github.audiz.fckcensor.ytmBackground.reset()
        authorized = false
        onLogout()
        deviceUserCode = null
    }

    fun startDeviceLogin() {
        if (deviceBusy) return
        deviceJob?.cancel()
        deviceJob = scope.launch {
            deviceBusy = true
            error = null
            val requested = YtmDeviceAuth.requestDeviceCode()
            val code = when (requested) {
                is YtmDeviceAuth.CodeRequestResult.Ok -> requested.code
                YtmDeviceAuth.CodeRequestResult.NetworkError -> {
                    // Ровно тот случай из скриншота: соединение сорвано на
                    // уровне TLS — DPI-сброс. VPN у пользователя per-app и
                    // приложение в него не входит — объясняем прямо.
                    error = "Соединение с google.com сорвалось (похоже на блокировку провайдером). " +
                        "Если VPN включён, а тут всё равно ошибка — в настройках VPN-приложения " +
                        "добавь приложение в список приложений, которые идут через VPN, и повтори."
                    deviceBusy = false
                    return@launch
                }
                is YtmDeviceAuth.CodeRequestResult.GoogleError -> {
                    error = "Google ответил отказом: ${requested.reason}"
                    deviceBusy = false
                    return@launch
                }
            }
            deviceUserCode = code.userCode
            deviceVerifyUrl = code.verificationUrl
            var intervalMs = code.intervalSec.coerceIn(3L, 30L) * 1000L
            val deadline = currentTimeMillis() + code.expiresInSec * 1000L
            while (isActive && currentTimeMillis() < deadline) {
                delay(intervalMs)
                if (!isActive) break
                when (val r = YtmDeviceAuth.pollToken(code.deviceCode)) {
                    is YtmDeviceAuth.PollResult.Pending -> Unit
                    is YtmDeviceAuth.PollResult.SlowDown -> intervalMs += 5_000L
                    is YtmDeviceAuth.PollResult.Failed -> {
                        error = "Вход не завершён: ${r.reason}"
                        deviceUserCode = null
                        break
                    }
                    is YtmDeviceAuth.PollResult.Success -> {
                        saveAppConfig(AppConfigKeys.YTM_ACCESS_TOKEN, r.tokens.accessToken)
                        saveAppConfig(AppConfigKeys.YTM_REFRESH_TOKEN, r.tokens.refreshToken ?: "")
                        saveAppConfig(
                            AppConfigKeys.YTM_TOKEN_EXPIRES_AT,
                            ((currentTimeMillis() / 1000L + r.tokens.expiresInSec) * 1000L).toString(),
                        )
                        deviceUserCode = null
                        io.github.audiz.fckcensor.ytmBackground.reset()
                        authorized = YtmCatalog.isAuthorized
                        break
                    }
                }
            }
            if (deviceUserCode != null) {
                error = "Код истёк — запроси новый"
                deviceUserCode = null
            }
            deviceBusy = false
        }
    }

    if (showWebLogin) {
        WebLoginDialog(
            target = WebLoginTarget.YOUTUBE_MUSIC,
            onResult = { capturedCookies ->
                saveAppConfig(AppConfigKeys.YTM_COOKIE, capturedCookies)
                io.github.audiz.fckcensor.ytmBackground.reset()
                authorized = YtmCatalog.isAuthorized
                showWebLogin = false
                error = null
            },
            onDismiss = { showWebLogin = false },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Аккаунт YouTube Music", style = MaterialTheme.typography.titleMedium)
        Text(
            "Вход нужен только для функций встроенного клиента. yt-dlp не использует этот аккаунт.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (authorized) {
            Text(
                "Вход выполнен. Каталог YouTube Music работает с твоим аккаунтом.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedButton(
                onClick = ::logout,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text("Выйти из YouTube Music")
            }
        } else {
            if (deviceUserCode != null) {
                Text(
                    "Откройте страницу в браузере",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    deviceVerifyUrl ?: "https://www.google.com/device",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text("и введите код", style = MaterialTheme.typography.bodySmall)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SelectionContainer {
                        Text(
                            deviceUserCode.orEmpty(),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(deviceUserCode.orEmpty()))
                        },
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Text("Скопировать")
                    }
                }
                Text(
                    "Ожидаем подтверждения в браузере.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        deviceJob?.cancel()
                        deviceJob = null
                        deviceUserCode = null
                        deviceBusy = false
                    },
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Text("Отмена")
                }
            } else {
                Button(
                    onClick = ::startDeviceLogin,
                    enabled = !deviceBusy,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Text(if (deviceBusy) "Запрашиваю код…" else "Войти по коду")
                }
                Text(
                    "Введите код на странице Google с телефона или компьютера. Оставьте этот экран открытым до подтверждения.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { showWebLogin = true },
                    enabled = !deviceBusy,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Text("Войти через браузер")
                }
                TextButton(onClick = {
                    manual = !manual
                    if (!manual) cookie = ""
                }) { Text(if (manual) "Скрыть ручной вход" else "Ручной вход") }
                if (manual) {
                    OutlinedTextField(
                        value = cookie,
                        onValueChange = { cookie = it; error = null },
                        label = { Text("Cookie music.youtube.com (или SAPISID=…)") },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        enabled = !deviceBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            val trimmed = cookie.trim()
                            // Принимаем и целиком заголовок Cookie, и одно значение SAPISID
                            val normalized = when {
                                trimmed.startsWith("SAPISID=", ignoreCase = true) -> {
                                    val v = trimmed.substringAfter('=')
                                    "__Secure-3PAPISID=$v; SAPISID=$v"
                                }
                                trimmed.startsWith("__Secure-3PAPISID=", ignoreCase = true) -> {
                                    val v = trimmed.substringAfter('=')
                                    "$trimmed; SAPISID=$v"
                                }
                                else -> trimmed
                            }
                            if (!normalized.contains("SAPISID=") && !normalized.contains("__Secure-3PAPISID=")) {
                                error = "В строке нет cookie SAPISID — скопируй заголовок Cookie целиком"
                            } else {
                                saveAppConfig(AppConfigKeys.YTM_COOKIE, normalized)
                                cookie = ""
                                io.github.audiz.fckcensor.ytmBackground.reset()
                                authorized = YtmCatalog.isAuthorized
                            }
                        },
                        enabled = cookie.isNotBlank() && !deviceBusy,
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Text("Войти по cookie")
                    }
                }
            }
        }
        // Диагностика доступности поиска — работает и с аккаунтом, и без.
        OutlinedButton(
            onClick = {
                diagBusy = true
                diag = null
                scope.launch {
                    val hits = runCatching { YtmCatalog.searchTracks("кино", limit = 5) }.getOrNull()
                    diag = when {
                        hits == null -> "Поиск: ошибка запроса (${YtmCatalog.lastError ?: "нет сети"})"
                        hits.isNotEmpty() -> "Поиск работает: найдено ${hits.size} треков (запрос «кино»)"
                        else -> "Поиск вернул пусто (${YtmCatalog.lastError ?: "пустой ответ YouTube"})"
                    }
                    diagBusy = false
                }
            },
            enabled = !diagBusy,
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
        ) {
            Text(if (diagBusy) "Проверяю…" else "Проверить поиск YouTube Music")
        }
        diag?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

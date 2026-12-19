@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.audiz.api.PlusStatus
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import io.github.audiz.isPlatformPickerSupported
import io.github.audiz.launchDirectoryPicker
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.audiz.YandexCookieService
import io.github.audiz.player.RecentPlaybackHistory
import kotlin.math.roundToInt


@Composable
internal fun DownloadFolderSettings(state: SettingsState, actions: SettingsActions) {
    val scope = rememberCoroutineScope()
    var pathInput by remember(state.musicStoragePath) { mutableStateOf(state.musicStoragePath) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }

    fun selectFolder(path: String) {
        if (checking) return
        val candidate = path.trim()
        pathInput = candidate
        checking = true
        saved = false
        error = false
        scope.launch {
            try {
                if (withContext(io.github.audiz.DispatcherIO) { io.github.audiz.canWriteMusicFolder(candidate) }) {
                    actions.onSaveMusicPath(candidate)
                    saved = true
                } else {
                    error = true
                }
            } finally {
                checking = false
            }
        }
    }

    NavigableTextField(
        value = pathInput,
        onValueChange = {
            pathInput = it
            error = false
            saved = false
        },
        enabled = !checking,
        isError = error,
        label = { Text("Папка загрузки") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (isPlatformPickerSupported) {
            OutlinedButton(
                enabled = !checking,
                onClick = {
                    launchDirectoryPicker { picked -> if (!picked.isNullOrBlank()) selectFolder(picked) }
                },
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Обзор…")
            }
        }
        if (pathInput.trim() != state.musicStoragePath && pathInput.isNotBlank()) {
            Button(onClick = { selectFolder(pathInput) }, enabled = !checking) {
                Text("Сохранить путь")
            }
        }
    }
    Text(
        when {
            checking -> "Проверяем запись…"
            error -> "Нет доступа для записи. Выберите существующую папку внутри Music. Текущая папка — ${state.musicStoragePath}"
            saved -> "Папка сохранена. Старые файлы останутся на месте."
            else -> "Треки сохраняются по сервисам и исполнителям. Раздачи — в папке Torrent. Старые файлы останутся на месте."
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun YandexAccountSettings(state: SettingsState, actions: SettingsActions) {
    val uriHandler = LocalUriHandler.current

    Text(
        text = "Вход в Яндекс Музыку",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "После входа в браузере скопируйте ссылку из адресной строки и вставьте её сюда. Не передавайте ссылку другим людям.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(6.dp))

    var tokenInput by remember(state.currentAccessToken) {
        mutableStateOf("")
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Button(
            onClick = { uriHandler.openUri(YandexCookieService.OAUTH_AUTH_URL) },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text(if (state.currentAccessToken.isBlank()) "Войти в браузере" else "Сменить аккаунт в браузере")
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    NavigableTextField(
        value = tokenInput,
        onValueChange = {
            tokenInput = it
            actions.onClearAuthStatus()
        },
        label = { Text("Ссылка после входа или токен") },
        singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth()
    )

    Spacer(modifier = Modifier.height(6.dp))

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = {
                actions.onSaveToken(tokenInput) { success ->
                    if (success) {
                        tokenInput = ""
                    }
                }
            },
            enabled = tokenInput.isNotBlank(),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text("Подключить аккаунт", maxLines = 1, softWrap = false)
        }

        if (state.authStatusMessage != null) {
            Text(
                text = state.authStatusMessage,
                color = if (state.authStatusMessage.startsWith("✅")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }

    if (state.currentAccessToken.isNotBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        val badgeColor = when (state.plusStatus) {
            PlusStatus.ACTIVE -> Color(0xFF4CAF50)
            PlusStatus.FULL_TRACKS -> MaterialTheme.colorScheme.primary
            PlusStatus.SIGN_IN_REQUIRED -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val (badgeTitle, badgeSubtitle) = when (state.plusStatus) {
            PlusStatus.ACTIVE -> "Яндекс Плюс активен" to null
            PlusStatus.INACTIVE -> "Яндекс Плюс неактивен" to null
            PlusStatus.FULL_TRACKS -> "Доступны полные треки" to "Яндекс не подтвердил статус Плюса."
            PlusStatus.UNKNOWN -> "Статус Плюса неизвестен" to "Яндекс не вернул данные о подписке."
            PlusStatus.SIGN_IN_REQUIRED -> "Нужен повторный вход" to "Войдите в Яндекс Музыку ещё раз."
            PlusStatus.UNAVAILABLE -> "Не удалось проверить Плюс" to "Повторите проверку позже."
            null -> "Проверяем Яндекс Плюс…" to null
        }

        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(
                containerColor = badgeColor.copy(alpha = 0.12f)
            ),
            border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth().wrapContentHeight()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = badgeTitle,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor
                    )
                    if (badgeSubtitle != null) Text(
                        text = badgeSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { actions.onRefreshPlusSubscription() },
                    enabled = state.plusStatus != null,
                    modifier = Modifier
                        .size(32.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Обновить статус подписки",
                        tint = badgeColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun WaveConnectionSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "🌊 Ynison WebSocket (Моя Волна)",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "Служба реального времени для синхронизации очереди и управления устройствами.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(modifier = Modifier.height(8.dp))

    FlowRow(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FilledTonalButton(
            onClick = { actions.onFetchYnisonSession() },
            enabled = !state.isFetchingYnison && state.currentAccessToken.isNotBlank(),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Text(if (state.isFetchingYnison) "⏳ Подключение..." else "🔄 Запросить Ynison Session")
        }

        if (state.ynisonWaveSessionId != null) {
            SelectionContainer(modifier = Modifier.align(Alignment.CenterVertically)) {
                Text(
                    text = "ID: ${state.ynisonWaveSessionId}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (!state.ynisonError.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(8.dp))
        Card(
            shape = RoundedCornerShape(8.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth().wrapContentHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("⚠️", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = "Сбой соединения с сервером Ynison",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                SelectionContainer {
                    Text(
                        text = state.ynisonError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "🛡️ Активирован резервный режим Rotor (Моя Волна продолжает играть без сбоев)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    } else if (state.ynisonWaveSessionId != null && !state.ynisonHost.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Подключено к хосту: ${state.ynisonHost}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun StorageSettings(state: SettingsState, actions: SettingsActions) {
    Text(
        text = "Управление хранилищем и кешем",
        style = MaterialTheme.typography.labelLarge
    )
    Spacer(modifier = Modifier.height(6.dp))

    var showDeleteAllConfirmation by remember { mutableStateOf(false) }

    FlowRow(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedButton(
            onClick = { actions.onClearPlaylistsCache() },
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteSweep,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Очистить кеш плейлистов")
        }

        OutlinedButton(
            onClick = { showDeleteAllConfirmation = true },
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)
        ) {
            Icon(
                imageVector = Icons.Filled.DeleteForever,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Удалить все скачанные треки")
        }
    }

    if (state.storageStatusMessage != null) {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = state.storageStatusMessage,
            color = if (state.storageStatusMessage.startsWith("✅")) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.error
            },
            style = MaterialTheme.typography.bodySmall
        )
    }

    if (showDeleteAllConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirmation = false },
            title = { Text("Удаление всей музыки") },
            text = {
                Text("Будут удалены все аудиофайлы в папке загрузок и её подпапках, включая добавленные вручную. Отменить удаление нельзя.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteAllConfirmation = false
                        actions.onClearAllDownloadedMusic()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Удалить всё")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showDeleteAllConfirmation = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
internal fun SupportSettings(actions: SettingsActions) {
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Поддержать проект",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Поддержать исходный проект YamSync на GitHub",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        var copiedLink by remember { mutableStateOf(false) }
        var projectOpenFailed by remember { mutableStateOf(false) }
        if (projectOpenFailed) {
            Text("Не удалось открыть браузер. Попробуйте ещё раз.", style = MaterialTheme.typography.bodySmall)
        }

        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        try {
                            uriHandler.openUri(io.github.audiz.support.PROJECT_GITHUB_URL)
                            projectOpenFailed = false
                            actions.onProjectOpened()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            projectOpenFailed = true
                        }
                    },
                    modifier = Modifier.weight(1f).height(40.dp).pointerHoverIcon(PointerIcon.Hand),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.StarBorder,
                        contentDescription = null,
                        tint = Color(0xFFFF922B),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Поставить звезду",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                }

                OutlinedIconButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(io.github.audiz.support.PROJECT_GITHUB_URL))
                        copiedLink = true
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(40.dp).pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(
                        imageVector = if (copiedLink) Icons.Filled.Check else Icons.Filled.ContentCopy,
                        contentDescription = "Скопировать ссылку",
                        tint = if (copiedLink) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun LogsSettings(state: SettingsState, actions: SettingsActions) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Отладка и логи",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "Просмотр и копирование журнала работы приложения",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        FilledTonalButton(
            onClick = { actions.onOpenLogs?.invoke() },
            modifier = Modifier.fillMaxWidth().pointerHoverIcon(PointerIcon.Hand),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Description,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Открыть журнал логов", maxLines = 1)
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "Детектор лагов UI (Watchdog)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Записывать в лог стек вызовов потоков при зависаниях интерфейса (>100мс)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = state.isUiWatchdogActive,
                onCheckedChange = actions.onToggleUiWatchdog,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.primary,
                    checkedTrackColor = MaterialTheme.colorScheme.primaryContainer,
                    uncheckedThumbColor = MaterialTheme.colorScheme.outline,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        }
    }
}

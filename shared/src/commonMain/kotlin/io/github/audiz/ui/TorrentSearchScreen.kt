package io.github.audiz.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.OutlinedButton

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import io.github.audiz.getPlatform
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.fckcensor.TorrentSearch
import io.github.audiz.AppConfigKeys
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig

internal fun fmtSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "${formatTorrentDecimal(bytes / 1073741824.0, 1)} ГБ"
    bytes >= 1L shl 20 -> "${formatTorrentDecimal(bytes / 1048576.0, 1)} МБ"
    bytes >= 1L shl 10 -> "${formatTorrentDecimal(bytes / 1024.0, 0)} КБ"
    else -> "$bytes Б"
}

private fun formatTorrentDecimal(value: Double, decimals: Int): String {
    if (decimals == 0) return kotlin.math.round(value).toLong().toString()
    val scaled = kotlin.math.round(value * 10.0).toLong()
    return "${scaled / 10}.${scaled % 10}"
}

/** Принимает только явно вставленную пользователем cookie его собственной сессии. */
internal fun normalizeRuTrackerSessionCookie(raw: String): String? {
    if (raw.contains('\r') || raw.contains('\n')) return null
    val value = raw.trim().removePrefix("Cookie:").trim()
    if (value.isEmpty()) return null
    val parts = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    val session = parts.firstOrNull { it.startsWith("bb_session=") }
        ?.substringAfter('=')?.trim()
    if (session.isNullOrEmpty()) return null
    return parts.joinToString("; ")
}

/**
 * Экран поиска торрент-раздач (открывается из кнопки «С торрента» и из меню трека).
 * Вводишь «исполнитель название» (или вставляешь magnet-ссылку) — получаешь список
 * раздач для скачивания в библиотеку (подкаталог «Торрент»). Потоковый
 * запуск отключён: воспроизводятся только полностью скачанные локальные файлы.
 */
@Composable
fun TorrentSearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<TorrentSearch.Result>,
    searching: Boolean,
    direct: Boolean,
    quality: String,
    onTracker: (Boolean, String) -> Unit,
    loginRequired: Boolean,
    onAccount: () -> Unit,
    error: String?,
    engineReport: String,
    fallbackQuery: String?,
    onSearch: () -> Unit,
    onDownload: (TorrentSearch.Result) -> Unit,
    onDelete: (TorrentSearch.Result) -> Unit,
    onDownloadMagnet: (String) -> Unit,
    onClose: () -> Unit,
) {
    val browseFiles = remember { getPlatform().name.startsWith("Android") }
    val actionLabel = if (browseFiles) "Выбрать треки" else "Скачать"
    var showRuTrackerLogin by remember { mutableStateOf(false) }
    var hasRuTrackerSession by remember { mutableStateOf(!loadAppConfig(AppConfigKeys.RUTRACKER_COOKIE).isNullOrBlank()) }
    var hasRuTrackerUserAgent by remember {
        mutableStateOf(!loadAppConfig(AppConfigKeys.RUTRACKER_USER_AGENT).isNullOrBlank())
    }
    val ruTrackerNeedsUserAgent = remember(hasRuTrackerSession, hasRuTrackerUserAgent) {
        loadAppConfig(AppConfigKeys.RUTRACKER_COOKIE).orEmpty().contains("cf_clearance=", ignoreCase = true) &&
            !hasRuTrackerUserAgent
    }
    var ruTrackerCookieDraft by remember { mutableStateOf("") }
    var ruTrackerUserAgentDraft by remember {
        mutableStateOf(loadAppConfig(AppConfigKeys.RUTRACKER_USER_AGENT).orEmpty())
    }
    var ruTrackerCookieError by remember { mutableStateOf<String?>(null) }
    val uriHandler = LocalUriHandler.current
    val closeFocus = remember { FocusRequester() }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Торрент-поиск",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose, modifier = Modifier.focusRequester(closeFocus)) {
                    Icon(Icons.Filled.Close, contentDescription = "Закрыть")
                }
            }
            val interactions = remember { MutableInteractionSource() }
            val editing = rememberSearchEditing(interactions)
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                interactionSource = interactions,
                readOnly = !editing.value,
                modifier = Modifier.fillMaxWidth().searchNavigation(
                    closeFocus, !editing.value || query.isEmpty(),
                    onConfirm = { editing.value = true; false },
                ),
                placeholder = { Text("Исполнитель — название, или magnet:…") },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = {
                        if (query.trim().startsWith("magnet:", ignoreCase = true)) onDownloadMagnet(query.trim())
                        else onSearch()
                    }, enabled = !searching && query.isNotBlank()) {
                        if (searching) {
                            CircularProgressIndicator(
                                modifier = Modifier.width(20.dp).height(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Filled.Search, contentDescription = "Искать")
                        }
                    }
                },
            )
            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    if (io.github.audiz.torrent.Trackers.direct != null) {
                        TrackerSelector(direct, quality, onTracker)
                    } else Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showRuTrackerLogin = true }, enabled = !searching) {
                            Text(
                                when {
                                    ruTrackerNeedsUserAgent -> "RuTracker: укажите User-Agent"
                                    hasRuTrackerSession -> "RuTracker: cookie сохранены"
                                    else -> "Вход в RuTracker"
                                },
                            )
                        }
                    }
                }
                item {
                    // До подтверждения выбора читаем только метаданные.
                    val trimmed = query.trim()
                    if (trimmed.startsWith("magnet:", ignoreCase = true)) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Magnet-ссылка распознана", fontWeight = FontWeight.Bold)
                                    Text(
                                        "Сначала получим список файлов от пиров.",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                Button(onClick = { onDownloadMagnet(trimmed) }) { Text(actionLabel) }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    if (direct && loginRequired && !trimmed.startsWith("magnet:", ignoreCase = true)) {
                        OutlinedButton(onClick = onAccount, modifier = Modifier.fillMaxWidth()) {
                            Text("Для поиска нужен вход в RuTracker. Открыть настройки")
                        }
                    }
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    fallbackQuery?.let {
                        Text(
                            "Дополнительно объединены результаты упрощённого запроса «$it».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (!searching && engineReport.isNotBlank()) {
                        Text(
                            "Движки: $engineReport",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
                items(results, key = { it.topicId ?: it.infoHash }) { r ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val open = { onDownload(r) }
                            val target = if (browseFiles) {
                                Modifier.clickable(role = Role.Button, onClickLabel = "Открыть список треков", onClick = open)
                            } else Modifier
                            Column(modifier = Modifier.weight(1f).then(target)) {
                                Text(
                                    r.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${fmtSize(r.sizeBytes)} · раздают: ${r.seeds} · ${r.source}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!browseFiles) TextButton(onClick = open) { Text(actionLabel) }
                            if (r.topicId == null) IconButton(onClick = { onDelete(r) }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Удалить торрент-кэш")
                            }
                        }
                    }
                }
            }
        }
    }
    if (showRuTrackerLogin) {
        AlertDialog(
            onDismissRequest = { showRuTrackerLogin = false },
            title = { Text("Сессия RuTracker") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "Бесконечная проверка Cloudflare во встроенном окне отключена. " +
                            "Приложение не обходит защиту сайта и не может автоматически забрать сессию из внешнего браузера.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = { uriHandler.openUri(io.github.audiz.fckcensor.TorrentSearch.RUTRACKER_LOGIN_URL) }) {
                        Text("Открыть страницу входа в браузере")
                    }
                    Text(
                        "После входа вставьте cookie своей сессии, содержащую bb_session=…. " +
                            "Можно вставить всю строку Cookie. Она хранится только в настройках приложения; никому её не передавайте. " +
                            "Действительность сессии и права аккаунта проверятся при поиске.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = ruTrackerCookieDraft,
                        onValueChange = {
                            ruTrackerCookieDraft = it
                            ruTrackerCookieError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Cookie сессии") },
                        placeholder = {
                            Text(if (hasRuTrackerSession) "Пусто — сохранить текущую Cookie" else "bb_session=…")
                        },
                        isError = ruTrackerCookieError != null,
                        minLines = 2,
                        maxLines = 4,
                    )
                    Text(
                        "Если в Cookie есть cf_clearance, также вставьте User-Agent того же браузера, " +
                            "в котором пройден вход: Cloudflare связывает эти параметры. " +
                            "Для обычной bb_session поле можно оставить пустым.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = ruTrackerUserAgentDraft,
                        onValueChange = {
                            ruTrackerUserAgentDraft = it
                            ruTrackerCookieError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("User-Agent браузера") },
                        placeholder = { Text("Mozilla/5.0 …") },
                        isError = ruTrackerCookieError != null,
                        minLines = 2,
                        maxLines = 4,
                    )
                    ruTrackerCookieError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val normalized = if (ruTrackerCookieDraft.isBlank() && hasRuTrackerSession) {
                        normalizeRuTrackerSessionCookie(loadAppConfig(AppConfigKeys.RUTRACKER_COOKIE).orEmpty())
                    } else {
                        normalizeRuTrackerSessionCookie(ruTrackerCookieDraft)
                    }
                    val normalizedUserAgent = TorrentSearch.normalizeRuTrackerUserAgent(ruTrackerUserAgentDraft)
                    when {
                        normalized == null -> {
                            ruTrackerCookieError = "Нужна непустая cookie вида bb_session=…, без переносов строк"
                        }
                        ruTrackerUserAgentDraft.isNotBlank() && normalizedUserAgent == null -> {
                            ruTrackerCookieError = "User-Agent должен быть одной ASCII-строкой длиной до 512 символов"
                        }
                        normalized.contains("cf_clearance=", ignoreCase = true) && normalizedUserAgent == null -> {
                            ruTrackerCookieError = "Для cf_clearance вставьте User-Agent того же браузера"
                        }
                        else -> {
                            saveAppConfig(AppConfigKeys.RUTRACKER_COOKIE, normalized)
                            saveAppConfig(AppConfigKeys.RUTRACKER_USER_AGENT, normalizedUserAgent.orEmpty())
                            hasRuTrackerSession = true
                            hasRuTrackerUserAgent = normalizedUserAgent != null
                            showRuTrackerLogin = false
                            ruTrackerCookieDraft = ""
                            onSearch()
                        }
                    }
                }) { Text("Сохранить и проверить поиском") }
            },
            dismissButton = {
                TextButton(onClick = { showRuTrackerLogin = false }) { Text("Отмена") }
            },
        )
    }
}

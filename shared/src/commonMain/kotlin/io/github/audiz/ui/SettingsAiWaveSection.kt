@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.audiz.ai.AiProviderConfig
import io.github.audiz.ai.AiProviderPreset
import io.github.audiz.ai.AiProviderTestResult
import io.github.audiz.currentTimeMillis

@Composable
internal fun WaveAiSettings(state: SettingsState, actions: SettingsActions) {
    val ai = state.aiWaveSettings
    val usage = state.aiTokenUsageStats
    var editingProvider by remember { mutableStateOf<AiProviderConfig?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "ИИ-волна",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (ai.isReady) {
                        "Активно провайдеров: ${ai.activeProviders.size} · запросы идут по порядку с авто-fallback"
                    } else {
                        "Запуск волны по тексту и истории, отсев оффтопа и подборки дня (BYOK)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = ai.enabled,
                onCheckedChange = actions.onToggleAiWaveEnabled,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            )
        }

        if (usage.totalRequests > 0) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = buildString {
                        append("Сессия: ${usage.totalRequests} зап. · ${usage.totalTokens} ток.")
                        usage.lastProviderLabel?.let { append(" · последний: $it") }
                        usage.lastLatencyMs?.let { append(" (${it} мс)") }
                    },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Text(
            text = "Провайдеры (по приоритету)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        if (ai.providers.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Добавьте бесплатный ключ Google AI Studio, Groq или OpenRouter — либо локальную Ollama. Порядок в списке определяет цепочку резервирования.",
                    modifier = Modifier.padding(10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            ai.providers.forEachIndexed { index, provider ->
                key(provider.id) {
                    AiProviderCard(
                        index = index,
                        total = ai.providers.size,
                        provider = provider,
                        isTesting = state.testingAiProviderId == provider.id,
                        testResult = state.aiProviderTestResults[provider.id],
                        onToggleEnabled = { actions.onToggleAiProviderEnabled(provider.id, it) },
                        onMoveUp = { actions.onMoveAiProvider(provider.id, -1) },
                        onMoveDown = { actions.onMoveAiProvider(provider.id, 1) },
                        onTest = { actions.onTestAiProvider(provider) },
                        onEdit = { editingProvider = provider },
                        onDelete = { actions.onRemoveAiProvider(provider.id) },
                    )
                }
            }
        }

        Text(
            text = "Добавить провайдера",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )

        AiProviderPresetGrid(
            onSelectPreset = { preset ->
                editingProvider = AiProviderConfig.fromPreset(
                    id = "${preset.name.lowercase()}_${currentTimeMillis()}",
                    preset = preset,
                )
            },
        )

        if (ai.providers.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
            )
            AiFeatureToggleRow(
                title = "AI-санитар пула",
                description = "В обычной волне включается только при подозрительных треках (ремиксы, каверы, оффтоп), в ИИ-волне проверяет каждый батч",
                checked = ai.enableBatchSanitizer,
                onCheckedChange = actions.onToggleAiBatchSanitizer,
            )
            AiFeatureToggleRow(
                title = "Коррекция ИИ-волны после 3 скипов",
                description = "Только для волн по запросу: после 3 скипов подряд ИИ уточняет подборку. Обычная Наша Волна меняет кластеры локально",
                checked = ai.enableSkipRecovery,
                onCheckedChange = actions.onToggleAiSkipRecovery,
            )
            AiFeatureToggleRow(
                title = "4 ИИ-волны дня",
                description = "Персональные карточки подборок в выборе волн (обновляются раз в 24 ч)",
                checked = ai.enableDailyWaves,
                onCheckedChange = actions.onToggleAiDailyWaves,
            )
        }
    }

    editingProvider?.let { draft ->
        AiProviderEditorDialog(
            initial = draft,
            onDismiss = { editingProvider = null },
            onSave = { saved ->
                actions.onUpsertAiProvider(saved)
                editingProvider = null
            },
        )
    }
}

@Composable
private fun AiFeatureToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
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

@Composable
private fun AiProviderCard(
    index: Int,
    total: Int,
    provider: AiProviderConfig,
    isTesting: Boolean,
    testResult: AiProviderTestResult?,
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (provider.isUsable) colors.outlineVariant.copy(alpha = 0.6f)
            else colors.error.copy(alpha = 0.35f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.primary.copy(alpha = 0.14f),
                ) {
                    Text(
                        text = "#${index + 1}",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.primary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = provider.label,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${provider.model} · ${provider.maskedApiKey()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = provider.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                )
            }

            if (testResult != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (testResult.success) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = if (testResult.success) colors.primary else colors.error,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = buildString {
                            append(testResult.message)
                            testResult.latencyMs?.let { append(" · ${it}\u00A0мс") }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (testResult.success) colors.primary else colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.25f))

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val compact = maxWidth < 315.dp
                val stacked = maxWidth < 265.dp
                val controlHeight = if (compact) 28.dp else 30.dp
                val textPaddingH = if (compact) 8.dp else 10.dp
                val primaryGap = if (compact) 5.dp else 6.dp
                val utilityGap = 4.dp

                val primaryActions: @Composable () -> Unit = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(primaryGap),
                    ) {
                        AiCardActionButton(
                            label = "Проверить",
                            icon = Icons.Filled.NetworkCheck,
                            enabled = !isTesting && provider.isUsable,
                            isLoading = isTesting,
                            containerColor = colors.primary.copy(alpha = 0.12f),
                            contentColor = colors.primary,
                            height = controlHeight,
                            horizontalPadding = textPaddingH,
                            onClick = onTest,
                        )
                        AiCardActionButton(
                            label = "Изменить",
                            icon = Icons.Filled.Edit,
                            enabled = true,
                            isLoading = false,
                            containerColor = colors.surfaceContainerHigh,
                            contentColor = colors.onSurface,
                            height = controlHeight,
                            horizontalPadding = textPaddingH,
                            onClick = onEdit,
                        )
                    }
                }

                val utilityActions: @Composable () -> Unit = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(utilityGap),
                    ) {
                        if (total > 1) {
                            AiCardIconAction(
                                icon = Icons.Filled.ArrowUpward,
                                contentDescription = "Выше",
                                enabled = index > 0,
                                tint = colors.onSurface,
                                containerColor = colors.surfaceContainerHigh,
                                size = controlHeight,
                                onClick = onMoveUp,
                            )
                            AiCardIconAction(
                                icon = Icons.Filled.ArrowDownward,
                                contentDescription = "Ниже",
                                enabled = index < total - 1,
                                tint = colors.onSurface,
                                containerColor = colors.surfaceContainerHigh,
                                size = controlHeight,
                                onClick = onMoveDown,
                            )
                        }
                        AiCardIconAction(
                            icon = Icons.Filled.DeleteOutline,
                            contentDescription = "Удалить",
                            enabled = true,
                            tint = colors.error,
                            containerColor = colors.error.copy(alpha = 0.10f),
                            size = controlHeight,
                            onClick = onDelete,
                        )
                    }
                }

                if (stacked) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        primaryActions()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            utilityActions()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        primaryActions()
                        utilityActions()
                    }
                }
            }
        }
    }
}

@Composable
private fun AiCardActionButton(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    isLoading: Boolean,
    containerColor: Color,
    contentColor: Color,
    height: Dp,
    horizontalPadding: Dp,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val effectiveContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.45f)
    val effectiveContent = if (enabled) contentColor else contentColor.copy(alpha = 0.4f)

    Surface(
        shape = shape,
        color = effectiveContainer,
        modifier = Modifier
            .height(height)
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 2.dp,
                    color = effectiveContent,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = effectiveContent,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = effectiveContent,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AiCardIconAction(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    tint: Color,
    containerColor: Color,
    size: Dp,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val effectiveContainer = if (enabled) containerColor else containerColor.copy(alpha = 0.4f)
    val effectiveTint = if (enabled) tint.copy(alpha = 0.9f) else tint.copy(alpha = 0.3f)

    Surface(
        shape = shape,
        color = effectiveContainer,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = effectiveTint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun AiProviderPresetGrid(
    onSelectPreset: (AiProviderPreset) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 540.dp) 4 else 2
        val rows = AiProviderPreset.entries.chunked(columns)
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            rows.forEach { rowPresets ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    rowPresets.forEach { preset ->
                        Surface(
                            shape = shape,
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .clip(shape)
                                .clickable(role = Role.Button) { onSelectPreset(preset) }
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = preset.compactButtonLabel(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    repeat(columns - rowPresets.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private fun AiProviderPreset.compactButtonLabel(): String = when (this) {
    AiProviderPreset.GOOGLE_AI_STUDIO -> "Google AI Studio"
    AiProviderPreset.GROQ -> "Groq"
    AiProviderPreset.OPENROUTER -> "OpenRouter"
    AiProviderPreset.CUSTOM_OPENAI -> "Свой API / Ollama"
}

@Composable
private fun AiProviderEditorDialog(
    initial: AiProviderConfig,
    onDismiss: () -> Unit,
    onSave: (AiProviderConfig) -> Unit,
) {
    val preset = initial.preset
    val uriHandler = LocalUriHandler.current
    var label by remember(initial) { mutableStateOf(initial.label) }
    var model by remember(initial) { mutableStateOf(initial.model) }
    var apiKey by remember(initial) { mutableStateOf(initial.apiKey) }
    var baseUrl by remember(initial) { mutableStateOf(initial.baseUrl) }
    var showKey by remember { mutableStateOf(false) }

    val canSave = model.trim().isNotEmpty() &&
        baseUrl.trim().isNotEmpty() &&
        (!preset.requiresApiKey || apiKey.trim().isNotEmpty())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = preset.displayName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = preset.keyHelpHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                preset.keyHelpUrl?.let { helpUrl ->
                    Row(
                        modifier = Modifier
                            .clickable(role = Role.Button) {
                                runCatching { uriHandler.openUri(helpUrl) }
                            }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            Icons.Filled.OpenInNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = "Получить бесплатный ключ",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(if (preset.requiresApiKey) "API-ключ" else "API-ключ (необязательно)") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showKey = !showKey },
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Icon(
                                imageVector = if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showKey) "Скрыть ключ" else "Показать ключ",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Модель") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (preset.suggestedModels.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        preset.suggestedModels.forEach { suggested ->
                            FilterChip(
                                selected = model.trim() == suggested,
                                onClick = { model = suggested },
                                label = {
                                    Text(
                                        text = suggested,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                            )
                        }
                    }
                }

                if (preset == AiProviderPreset.CUSTOM_OPENAI) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Endpoint URL (/v1/chat/completions)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Название") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initial.copy(
                            label = label,
                            model = model,
                            apiKey = apiKey,
                            baseUrl = baseUrl,
                        ).normalized()
                    )
                },
                enabled = canSave,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
            ) {
                Text("Отмена")
            }
        },
    )
}

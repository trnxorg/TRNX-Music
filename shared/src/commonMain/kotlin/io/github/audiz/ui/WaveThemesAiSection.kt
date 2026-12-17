@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.audiz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.wave.WaveEngineSource
import io.github.audiz.wave.ai.AiDailyWaveCard
import io.github.audiz.wave.ai.AiVoiceInputPhase
import io.github.audiz.wave.ai.AiVoiceInputState

private val AI_PROMPT_EXAMPLES = listOf(
    "Ночной синтвейв без металла",
    "Похожее за последние 3 дня",
    "Спокойный фон для работы",
)

@Composable
internal fun AiWavePromptBox(
    prompt: String,
    onPromptChange: (String) -> Unit,
    isPlanning: Boolean,
    requestFocusOnMount: Boolean,
    voiceInput: AiVoiceInputState = AiVoiceInputState(),
    onSubmit: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val focusRequester = remember { FocusRequester() }
    val isVoiceRecording = voiceInput.phase == AiVoiceInputPhase.RECORDING
    val isVoiceTranscribing = voiceInput.phase == AiVoiceInputPhase.TRANSCRIBING
    val isVoiceBusy = isVoiceRecording || isVoiceTranscribing
    val useBottomActions = prompt.length > 28 || prompt.contains('\n')
    val showExamples = isFocused && prompt.isBlank()
    val hasVoiceStatus = isVoiceBusy || !voiceInput.errorMessage.isNullOrBlank()
    val isExpanded = showExamples || hasVoiceStatus || useBottomActions
    val showSubmitButton = isFocused || prompt.isNotBlank() || isPlanning
    val borderColor = when {
        isVoiceRecording -> colors.error.copy(alpha = 0.78f)
        isFocused || prompt.isNotBlank() -> colors.primary.copy(alpha = 0.72f)
        else -> colors.primary.copy(alpha = 0.34f)
    }

    LaunchedEffect(requestFocusOnMount) {
        if (requestFocusOnMount) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    fun submitCurrent() {
        val clean = prompt.trim()
        if (clean.isNotEmpty() && !isPlanning && !isVoiceBusy) {
            onSubmit(clean)
        }
    }

    val promptActionButtons: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (voiceInput.isAvailable) {
                val micEnabled = !isPlanning && !isVoiceTranscribing
                val micBg = if (isVoiceRecording) colors.error.copy(alpha = 0.18f) else colors.surfaceContainerHigh
                val micTint = if (isVoiceRecording) colors.error else colors.onSurfaceVariant
                Surface(
                    shape = CircleShape,
                    color = micBg,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(enabled = micEnabled, role = Role.Button, onClick = voiceInput.onToggle)
                        .pointerHoverIcon(if (micEnabled) PointerIcon.Hand else PointerIcon.Default),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        when {
                            isVoiceTranscribing -> CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = colors.primary,
                            )
                            isVoiceRecording -> Icon(
                                imageVector = Icons.Filled.Stop,
                                contentDescription = "Остановить запись голоса",
                                tint = micTint,
                                modifier = Modifier.size(17.dp),
                            )
                            else -> Icon(
                                imageVector = Icons.Filled.Mic,
                                contentDescription = "Ввести голосом",
                                tint = micTint,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }
            if (showSubmitButton) {
                FilledTonalIconButton(
                    onClick = ::submitCurrent,
                    enabled = prompt.isNotBlank() && !isPlanning && !isVoiceBusy,
                    modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    if (isPlanning) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Запустить ИИ-волну",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.primary.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = if (isExpanded) 8.dp else 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 34.dp),
                verticalAlignment = if (useBottomActions) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier
                        .padding(top = if (useBottomActions) 2.dp else 0.dp)
                        .size(18.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            runCatching { focusRequester.requestFocus() }
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (prompt.isEmpty()) {
                        Text(
                            text = "Опиши волну: настроение, жанр или период…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant.copy(alpha = 0.75f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = prompt,
                        onValueChange = onPromptChange,
                        singleLine = false,
                        minLines = 1,
                        maxLines = 5,
                        enabled = !isVoiceBusy,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                        cursorBrush = SolidColor(colors.primary),
                        interactionSource = interactionSource,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitCurrent() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onPreviewKeyEvent { event ->
                                when {
                                    event.type == KeyEventType.KeyDown && event.key == Key.Enter && !event.isShiftPressed -> {
                                        submitCurrent()
                                        true
                                    }
                                    event.type == KeyEventType.KeyDown && event.key == Key.Escape -> {
                                        focusManager.clearFocus()
                                        true
                                    }
                                    else -> false
                                }
                            },
                    )
                }
                if (!useBottomActions) {
                    promptActionButtons()
                }
            }

            if (useBottomActions) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Очистить",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !isPlanning && !isVoiceBusy, role = Role.Button) {
                                onPromptChange("")
                            }
                            .pointerHoverIcon(if (!isPlanning && !isVoiceBusy) PointerIcon.Hand else PointerIcon.Default)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    promptActionButtons()
                }
            }

            if (hasVoiceStatus) {
                Spacer(Modifier.height(6.dp))
                if (isVoiceRecording) {
                    val secs = voiceInput.elapsedSeconds.toString().padStart(2, '0')
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.error),
                            )
                            Text(
                                text = "Слушаю… 0:$secs · нажмите ■ чтобы завершить",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.error,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "Отмена",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(role = Role.Button, onClick = voiceInput.onCancel)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                } else if (isVoiceTranscribing) {
                    Text(
                        text = "Распознаю речь…",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (!voiceInput.errorMessage.isNullOrBlank()) {
                    Text(
                        text = voiceInput.errorMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            AnimatedVisibility(
                visible = showExamples,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AI_PROMPT_EXAMPLES.forEach { sample ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !isPlanning && !isVoiceBusy, role = Role.Button) {
                                    onPromptChange(sample)
                                    onSubmit(sample)
                                }
                                .pointerHoverIcon(PointerIcon.Hand),
                        ) {
                            Text(
                                text = sample,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AiDailyWaveHeader(
    expanded: Boolean,
    count: Int,
    isLoading: Boolean,
    onToggleExpanded: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val borderColor = if (expanded) {
        colors.primary.copy(alpha = 0.45f)
    } else {
        colors.outlineVariant.copy(alpha = 0.4f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
            .clip(shape)
            .background(colors.surfaceContainerLow)
            .border(1.dp, borderColor, shape)
            .clickable(role = Role.Button, onClick = onToggleExpanded)
            .pointerHoverIcon(PointerIcon.Hand)
            .heightIn(min = 36.dp)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = "ИИ-волны дня",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count > 0) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.primary.copy(alpha = 0.14f),
            ) {
                Text(
                    text = "$count",
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = colors.primary,
            )
        } else if (expanded) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRefresh)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = "Обновить ИИ-волны дня",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Icon(
            imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            contentDescription = if (expanded) "Свернуть ИИ-волны дня" else "Раскрыть ИИ-волны дня",
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun AiDailyWaveRow(
    card: AiDailyWaveCard,
    isActive: Boolean,
    compact: Boolean,
    onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val border = if (isActive) colors.primary.copy(alpha = 0.65f) else colors.outlineVariant.copy(alpha = 0.4f)
    val bg = if (isActive) colors.primary.copy(alpha = 0.12f) else colors.surfaceContainerLow

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onSelect)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 8.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(17.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (card.subtitle.isNotBlank()) {
                Text(
                    text = card.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        WaveSourcePill(
            source = WaveEngineSource.OUR_AI,
            emphasized = isActive,
            compact = compact,
        )
    }
}

@Composable
internal fun AiWaveSetupHintRow(onOpenSettings: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainerLow)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onOpenSettings)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.AutoAwesome,
            contentDescription = null,
            tint = colors.primary.copy(alpha = 0.8f),
            modifier = Modifier.size(16.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "ИИ-волна",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Подключить бесплатный ключ в Настройках волны",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

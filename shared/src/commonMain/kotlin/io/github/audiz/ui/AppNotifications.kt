package io.github.audiz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

enum class AppNotificationKind {
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
}

data class AppNotification(
    val id: Long,
    val message: String,
    val kind: AppNotificationKind,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    val onClick: (() -> Unit)? = null,
    val autoDismissMs: Long = 3500L,
)

class AppNotificationController {
    var current by mutableStateOf<AppNotification?>(null)
        private set

    private var nextId: Long = 1L

    fun show(
        rawMessage: String,
        kind: AppNotificationKind? = null,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        autoDismissMs: Long? = null,
    ) {
        val trimmed = rawMessage.trim()
        if (trimmed.isEmpty()) return

        val resolvedKind = kind ?: classifyNotificationKind(trimmed)
        val cleanText = stripLeadingStatusEmoji(trimmed)
        val duration = autoDismissMs ?: when (resolvedKind) {
            AppNotificationKind.ERROR -> 6_000L
            AppNotificationKind.WARNING -> 5_500L
            AppNotificationKind.SUCCESS -> 3_500L
            AppNotificationKind.INFO -> 3_500L
        }

        current = AppNotification(
            id = nextId++,
            message = cleanText,
            kind = resolvedKind,
            actionLabel = actionLabel,
            onAction = onAction,
            onClick = onClick,
            autoDismissMs = duration,
        )
    }

    fun dismiss() {
        current = null
    }
}

internal fun classifyNotificationKind(message: String): AppNotificationKind {
    val trimmed = message.trim()
    val lower = trimmed.lowercase()
    return when {
        trimmed.startsWith("❌") || lower.startsWith("ошибка") || lower.startsWith("не удалось") ->
            AppNotificationKind.ERROR
        trimmed.startsWith("⚠️") -> AppNotificationKind.WARNING
        trimmed.startsWith("✅") -> AppNotificationKind.SUCCESS
        else -> AppNotificationKind.INFO
    }
}

private val LEADING_STATUS_PREFIXES = listOf("❌", "⚠️", "⚠", "✅", "ℹ️", "ℹ", "⏳", "🗑", "🗑️")

private fun stripLeadingStatusEmoji(message: String): String {
    var result = message.trim()
    for (prefix in LEADING_STATUS_PREFIXES) {
        if (result.startsWith(prefix)) {
            result = result.removePrefix(prefix).trimStart()
            break
        }
    }
    return result.ifEmpty { message.trim() }
}

@Composable
fun AppNotificationOverlay(
    controller: AppNotificationController,
    modifier: Modifier = Modifier,
) {
    val current = controller.current
    var lastVisible by remember { mutableStateOf<AppNotification?>(null) }
    if (current != null) {
        lastVisible = current
    }

    LaunchedEffect(current?.id) {
        val active = current ?: return@LaunchedEffect
        if (active.autoDismissMs > 0L) {
            delay(active.autoDismissMs)
            if (controller.current?.id == active.id) {
                controller.dismiss()
            }
        }
    }

    AnimatedVisibility(
        visible = current != null,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        modifier = modifier
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .widthIn(max = 440.dp),
    ) {
        val notification = current ?: lastVisible ?: return@AnimatedVisibility
        val colors = MaterialTheme.colorScheme
        val isErrorLike = notification.kind == AppNotificationKind.ERROR ||
            notification.kind == AppNotificationKind.WARNING

        val containerColor = if (isErrorLike) colors.errorContainer else colors.surfaceContainerHigh
        val contentColor = if (isErrorLike) colors.onErrorContainer else colors.onSurface
        val borderColor = when (notification.kind) {
            AppNotificationKind.ERROR, AppNotificationKind.WARNING -> colors.error.copy(alpha = 0.35f)
            AppNotificationKind.SUCCESS -> colors.primary.copy(alpha = 0.4f)
            AppNotificationKind.INFO -> colors.outlineVariant.copy(alpha = 0.7f)
        }
        val icon = when (notification.kind) {
            AppNotificationKind.ERROR -> Icons.Filled.ErrorOutline
            AppNotificationKind.WARNING -> Icons.Filled.Warning
            AppNotificationKind.SUCCESS -> Icons.Filled.CheckCircle
            AppNotificationKind.INFO -> Icons.Filled.Info
        }
        val iconTint = if (isErrorLike) colors.error else colors.primary

        val shape = RoundedCornerShape(16.dp)
        Surface(
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier
                .fillMaxWidth()
                .shadow(8.dp, shape),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp),
                )
                val textModifier = if (notification.onClick != null) {
                    Modifier
                        .weight(1f)
                        .clickable {
                            notification.onClick.invoke()
                            controller.dismiss()
                        }
                        .pointerHoverIcon(PointerIcon.Hand)
                } else {
                    Modifier.weight(1f)
                }
                Column(modifier = textModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = notification.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (notification.onClick != null && notification.kind == AppNotificationKind.ERROR) {
                        Text(
                            text = "Нажмите, чтобы открыть логи",
                            style = MaterialTheme.typography.labelSmall,
                            color = contentColor.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (notification.actionLabel != null && notification.onAction != null) {
                    TextButton(
                        onClick = {
                            notification.onAction.invoke()
                            controller.dismiss()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                    ) {
                        Text(
                            text = notification.actionLabel,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                IconButton(
                    onClick = controller::dismiss,
                    modifier = Modifier.size(36.dp).pointerHoverIcon(PointerIcon.Hand),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Закрыть уведомление",
                        tint = contentColor.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

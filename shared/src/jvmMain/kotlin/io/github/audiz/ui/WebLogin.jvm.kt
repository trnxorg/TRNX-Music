package io.github.audiz.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * На desktop встроенного WebView нет — браузерный вход недоступен,
 * используй ручной ввод токена (второй способ в настройках).
 */
@Composable
actual fun WebLoginDialog(
    target: WebLoginTarget,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Понятно") } },
        title = { Text("Вход через браузер") },
        text = {
            Text(
                "На этой платформе вход через встроенный браузер недоступен. " +
                    "Воспользуйся ручным вводом токена ниже в настройках."
            )
        },
    )
}

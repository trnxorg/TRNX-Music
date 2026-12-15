package org.trnx.music.handheld

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
fun HandheldSettings() {
    val controls = LocalHandheldControls.current ?: return
    val config = controls.config
    var binding by remember { mutableStateOf<Command?>(null) }
    var testing by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf(false) }
    val confirm = config.label(Command.Accept)
    val back = config.label(Command.Back)

    Option("Подсказки внизу экрана", config.hints) { controls.update(config.copy(hints = it)) }
    ActionRow("Проверить кнопки", "Нажать…") { testing = true }
    Heading("Раскладка")
    Note("При выборе раскладки назначения кнопок сбросятся.")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ controls.update(config.preset(false)) }, Modifier.weight(1f)) { Text("Xbox") }
        OutlinedButton({ controls.update(config.preset(true)) }, Modifier.weight(1f)) { Text("Nintendo") }
    }
    Option("Поменять подписи A и B", config.swapAB) { controls.update(config.copy(swapAB = it)) }
    Option("Поменять подписи X и Y", config.swapXY) { controls.update(config.copy(swapXY = it)) }
    Note("Подписи меняют только подсказки. Кнопки сохраняют свои действия.")
    ActionRow("Поменять подтверждение и возврат", "$confirm / $back") {
        controls.update(config.swapConfirmAndBack())
    }
    Note("В меню $confirm — выбрать, $back — назад. В плеере ${config.label(Command.Play)} — " +
        "играть или приостановить, ${config.label(Command.Like)} — лайк. Обе пары меняются одновременно.")
    Heading("Воспроизведение")
    Option("Перемотка при удержании", config.holdSeek) { controls.update(config.copy(holdSeek = it)) }
    if (config.holdSeek) {
        Note("Удерживайте кнопку предыдущего или следующего трека. Отпустите, чтобы перейти к выбранному месту.")
        Option("Удвоить скорость перемотки", config.speed == 2) {
            controls.update(config.copy(speed = if (it) 2 else 1))
        }
    }
    VolumeKeySettings(controls)
    Heading("Назначения кнопок")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!browser, { browser = false }, label = { Text("Плеер") })
        FilterChip(browser, { browser = true }, label = { Text("Медиатека") })
    }
    if (browser) {
        Note("Крестовина и левый стик перемещают выделение. Правый стик прокручивает список.")
        Note("Удерживайте $confirm на треке, чтобы открыть меню «⋮».")
    }
    Note("Выберите действие и нажмите кнопку. Если она занята, действия поменяются местами.")
    Command.entries.filter { it.browser == browser }.forEach { command ->
        ActionRow(command.title, config.label(command)) { binding = command }
    }
    TextButton(onClick = { controls.update(config.resetKeys()) }) { Text("Сбросить назначения") }

    if (testing || binding != null) {
        val target = binding
        val dismiss = { testing = false; binding = null }
        Dialog(onDismissRequest = dismiss) {
            var message by remember { mutableStateOf("") }
            PadWindow(PadMode.Capture, config) { event ->
                val key = event.key
                if (target == null) {
                    if (event.down) {
                        val action = config.action(key, false)?.title ?: "Свободно"
                        val menu = if (key.arrow) "Навигация" else config.action(key, true)?.title ?: "Свободно"
                        message = "${config.label(key)} · Android ${key.code}\nПлеер — $action\nМедиатека — $menu"
                    } else if (key == config.key(Command.Back)) dismiss()
                } else if (!event.down) {
                    if (target.browser && key.arrow) {
                        message = "Крестовина используется для навигации. Нажмите другую кнопку."
                    } else {
                        controls.update(config.bind(target, key))
                        dismiss()
                    }
                }
            }
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(target?.title ?: "Проверка кнопок", style = MaterialTheme.typography.titleMedium)
                    Text(message.ifBlank { "Нажмите кнопку на геймпаде" })
                    if (target == null) Note("$back — закрыть")
                    TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End)) {
                        Text(if (target == null) "Готово" else "Отмена")
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(label: String) {
    Text(label, Modifier.padding(top = 16.dp, bottom = 6.dp), color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleMedium)
}

@Composable
internal fun Note(label: String) {
    Text(label, Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun Option(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ActionRow(label: String, value: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = click),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, color = MaterialTheme.colorScheme.primary)
    }
}

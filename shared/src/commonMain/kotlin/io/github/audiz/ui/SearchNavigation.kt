package io.github.audiz.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/** Null means leave the list. Up from the first row returns to the query. */
internal fun nextSuggestion(selected: Int, count: Int, down: Boolean): Int? {
    if (count == 0) return null
    val next = selected + if (down) 1 else -1
    return next.takeIf { it in -1 until count }
}

@Composable
internal fun Modifier.searchNavigation(
    fallback: FocusRequester,
    empty: Boolean,
    onVertical: (Boolean) -> Boolean = { false },
    onConfirm: () -> Boolean = { false },
    onEscape: () -> Boolean = { false },
): Modifier {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val direction = when (event.key) {
            Key.DirectionDown, Key.DirectionUp -> {
                val down = event.key == Key.DirectionDown
                if (onVertical(down)) return@onPreviewKeyEvent true
                if (down) FocusDirection.Down else FocusDirection.Up
            }
            Key.DirectionLeft -> if (empty) FocusDirection.Left else return@onPreviewKeyEvent false
            Key.DirectionRight -> if (empty) FocusDirection.Right else return@onPreviewKeyEvent false
            Key.DirectionCenter, Key.ButtonA -> {
                if (!onConfirm()) keyboard?.show()
                return@onPreviewKeyEvent true
            }
            Key.Escape -> {
                if (!onEscape()) {
                    keyboard?.hide()
                    fallback.requestFocus()
                }
                return@onPreviewKeyEvent true
            }
            else -> return@onPreviewKeyEvent false
        }
        keyboard?.hide()
        if (!focus.moveFocus(direction)) fallback.requestFocus()
        true
    }
}

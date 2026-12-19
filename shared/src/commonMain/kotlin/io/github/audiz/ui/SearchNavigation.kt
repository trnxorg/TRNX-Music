package io.github.audiz.ui

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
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

// Focus can be restored by Android when a dialog closes. Only a tap or an explicit
// confirmation starts a text editing session on a handheld.
@Composable
internal fun rememberSearchEditing(interactions: MutableInteractionSource, visible: Boolean = true): MutableState<Boolean> {
    val handheld = org.trnx.music.handheld.LocalHandheldControls.current != null
    val editing = remember(handheld) { mutableStateOf(!handheld) }
    if (handheld) {
        val active = visible && LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(interactions, active) {
            if (!active) {
                editing.value = false
                return@LaunchedEffect
            }
            interactions.interactions.collect {
                when (it) {
                    is PressInteraction.Release -> editing.value = true
                    is FocusInteraction.Unfocus -> editing.value = false
                }
            }
        }
    }
    return editing
}

/** Null means leave the list. Up from the first row returns to the query. */
internal fun nextSuggestion(selected: Int, count: Int, down: Boolean): Int? {
    if (count == 0) return null
    val next = selected + if (down) 1 else -1
    return next.takeIf { it in -1 until count }
}

@Composable
internal fun Modifier.searchNavigation(
    fallback: FocusRequester? = null,
    navigateHorizontally: Boolean,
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
            Key.DirectionLeft -> if (navigateHorizontally) FocusDirection.Left else return@onPreviewKeyEvent false
            Key.DirectionRight -> if (navigateHorizontally) FocusDirection.Right else return@onPreviewKeyEvent false
            Key.DirectionCenter, Key.ButtonA -> {
                if (!onConfirm()) keyboard?.show()
                return@onPreviewKeyEvent true
            }
            Key.Escape -> {
                if (!onEscape()) {
                    keyboard?.hide()
                    fallback?.requestFocus() ?: focus.clearFocus()
                }
                return@onPreviewKeyEvent true
            }
            else -> return@onPreviewKeyEvent false
        }
        keyboard?.hide()
        if (!focus.moveFocus(direction)) {
            if (fallback != null) fallback.requestFocus()
            else if (direction == FocusDirection.Up || direction == FocusDirection.Down) {
                focus.moveFocus(if (direction == FocusDirection.Up) FocusDirection.Previous else FocusDirection.Next)
            }
        }
        true
    }
}

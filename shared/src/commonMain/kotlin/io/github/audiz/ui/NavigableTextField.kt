package io.github.audiz.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.VisualTransformation
import org.trnx.music.handheld.LocalHandheldControls

/** On handhelds, traversing a form must not start an editing session. */
@Composable
internal fun NavigableInput(
    modifier: Modifier,
    content: @Composable (Modifier, MutableInteractionSource, Boolean) -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    if (LocalHandheldControls.current == null) {
        content(modifier, interactions, false)
        return
    }
    var editing by rememberSearchEditing(interactions)
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(editing) {
        if (editing) keyboard?.show()
    }
    val navigation = modifier
        .searchNavigation(
            navigateHorizontally = !editing || WindowInsets.ime.getBottom(LocalDensity.current) == 0,
            onVertical = {
                editing = false
                false
            },
            onConfirm = {
                if (editing) keyboard?.show() else editing = true
                true
            },
            onEscape = {
                val wasEditing = editing
                editing = false
                keyboard?.hide()
                wasEditing
            },
        )
        .onPreviewKeyEvent {
            if (!editing && it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.NumPadEnter)) {
                editing = true
                true
            } else false
        }
    content(navigation, interactions, !editing)
}

@Composable
internal fun NavigableTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    shape: Shape = OutlinedTextFieldDefaults.shape,
) {
    NavigableInput(modifier) { navigation, interactions, readOnly ->
        OutlinedTextField(
            value, onValueChange, modifier = navigation, interactionSource = interactions, readOnly = readOnly,
            enabled = enabled, label = label, placeholder = placeholder, trailingIcon = trailingIcon,
            isError = isError, visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
            singleLine = singleLine, minLines = minLines, maxLines = maxLines, shape = shape,
        )
    }
}

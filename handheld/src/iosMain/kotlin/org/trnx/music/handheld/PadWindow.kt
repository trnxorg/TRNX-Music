package org.trnx.music.handheld

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal actual fun PadWindow(
    mode: PadMode, controls: Controls, cancel: () -> Unit, onBack: (() -> Unit)?, handle: (Stroke) -> Unit,
) = Unit

@Composable
internal actual fun VolumeKeySettings(controls: HandheldControls) = Unit

@Composable
internal actual fun BindVolumeKeys(enabled: Boolean, previous: () -> Unit, next: () -> Unit) = Unit

@Composable
internal actual fun ButtonLabel(label: String, color: Color) {
    Text(label, Modifier.padding(horizontal = 4.dp), color = color, fontSize = 11.sp,
        lineHeight = 13.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Bold, maxLines = 1)
}

actual fun Modifier.handheldTrackMenu(onDismiss: () -> Unit): Modifier = this

package org.trnx.music.handheld

import androidx.compose.runtime.Composable

@Composable
internal actual fun PadWindow(
    mode: PadMode, controls: Controls, cancel: () -> Unit, onBack: (() -> Unit)?, handle: (Stroke) -> Unit,
) = Unit

@Composable
internal actual fun VolumeKeySettings(controls: HandheldControls) = Unit

@Composable
internal actual fun BindVolumeKeys(enabled: Boolean, previous: () -> Unit, next: () -> Unit) = Unit

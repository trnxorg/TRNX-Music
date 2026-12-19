package io.github.audiz.wave.ai

import androidx.compose.runtime.Composable

internal actual fun isDesktopMicAvailable(): Boolean = false

internal actual fun startDesktopMicSession(maxSeconds: Int): DesktopMicSession? = null

@Composable
internal actual fun rememberNativeSpeechLauncher(
    onText: (String) -> Unit,
    onError: (String) -> Unit,
    onActiveChanged: (Boolean) -> Unit,
): (() -> Unit)? = null

package io.github.audiz.wave.ai

import androidx.compose.runtime.Composable

internal interface DesktopMicSession {
    fun stopAndCollectPcm(): ByteArray
    fun abort()
}

internal expect fun isDesktopMicAvailable(): Boolean

internal expect fun startDesktopMicSession(maxSeconds: Int = 20): DesktopMicSession?

@Composable
internal expect fun rememberNativeSpeechLauncher(
    onText: (String) -> Unit,
    onError: (String) -> Unit,
    onActiveChanged: (Boolean) -> Unit,
): (() -> Unit)?

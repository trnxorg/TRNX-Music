package io.github.audiz.wave.ai

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import io.github.audiz.ai.WavEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_RECORDING_SECONDS = 20
private const val MIN_PCM_BYTES = 8_000

enum class AiVoiceInputPhase {
    IDLE,
    RECORDING,
    TRANSCRIBING,
}

data class AiVoiceInputState(
    val isAvailable: Boolean = false,
    val phase: AiVoiceInputPhase = AiVoiceInputPhase.IDLE,
    val elapsedSeconds: Int = 0,
    val errorMessage: String? = null,
    val onToggle: () -> Unit = {},
    val onCancel: () -> Unit = {},
)

@Composable
fun rememberAiVoiceInput(
    hasCloudStt: Boolean,
    transcribeWav: (suspend (ByteArray) -> Result<String>)?,
    onResult: (String) -> Unit,
    onRecordingStateChanged: (Boolean) -> Unit = {},
): AiVoiceInputState {
    val scope = rememberCoroutineScope()
    val latestTranscribe by rememberUpdatedState(transcribeWav)
    val latestOnResult by rememberUpdatedState(onResult)
    val latestOnRecordingChanged by rememberUpdatedState(onRecordingStateChanged)

    var phase by remember { mutableStateOf(AiVoiceInputPhase.IDLE) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var desktopMicReady by remember { mutableStateOf(false) }
    var activeSession by remember { mutableStateOf<DesktopMicSession?>(null) }
    var timerJob by remember { mutableStateOf<Job?>(null) }

    val nativeLauncher = rememberNativeSpeechLauncher(
        onText = { recognized ->
            errorMessage = null
            phase = AiVoiceInputPhase.IDLE
            latestOnResult(recognized)
        },
        onError = { message ->
            errorMessage = message
            phase = AiVoiceInputPhase.IDLE
        },
        onActiveChanged = { active ->
            phase = if (active) AiVoiceInputPhase.RECORDING else AiVoiceInputPhase.IDLE
            latestOnRecordingChanged(active)
        },
    )

    LaunchedEffect(nativeLauncher) {
        if (nativeLauncher == null) {
            desktopMicReady = withContext(Dispatchers.Default) {
                runCatching { isDesktopMicAvailable() }.getOrDefault(false)
            }
        }
    }

    fun finishAndTranscribe() {
        val session = activeSession ?: return
        activeSession = null
        timerJob?.cancel()
        timerJob = null
        phase = AiVoiceInputPhase.TRANSCRIBING
        latestOnRecordingChanged(false)

        scope.launch {
            try {
                val pcmBytes = withContext(Dispatchers.Default) {
                    runCatching { session.stopAndCollectPcm() }.getOrDefault(ByteArray(0))
                }
                if (pcmBytes.size < MIN_PCM_BYTES) {
                    errorMessage = "Запись слишком короткая — попробуйте ещё раз"
                    phase = AiVoiceInputPhase.IDLE
                    return@launch
                }
                val wavBytes = withContext(Dispatchers.Default) {
                    WavEncoder.encodePcm16Mono(pcmBytes)
                }
                val stt = latestTranscribe
                if (stt == null) {
                    errorMessage = "Распознавание речи не настроено"
                    phase = AiVoiceInputPhase.IDLE
                    return@launch
                }
                val result = stt(wavBytes)
                result.onSuccess { text ->
                    errorMessage = null
                    phase = AiVoiceInputPhase.IDLE
                    latestOnResult(text)
                }.onFailure { err ->
                    errorMessage = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось распознать речь"
                    phase = AiVoiceInputPhase.IDLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Ошибка распознавания речи"
                phase = AiVoiceInputPhase.IDLE
            }
        }
    }

    fun cancelCapture() {
        timerJob?.cancel()
        timerJob = null
        val session = activeSession
        activeSession = null
        if (session != null) {
            scope.launch(Dispatchers.Default) {
                runCatching { session.abort() }
            }
            latestOnRecordingChanged(false)
        }
        elapsedSeconds = 0
        if (phase == AiVoiceInputPhase.RECORDING) {
            phase = AiVoiceInputPhase.IDLE
        }
    }

    fun startDesktopCapture() {
        errorMessage = null
        elapsedSeconds = 0
        phase = AiVoiceInputPhase.RECORDING
        latestOnRecordingChanged(true)

        scope.launch {
            try {
                val session = withContext(Dispatchers.Default) {
                    startDesktopMicSession(MAX_RECORDING_SECONDS)
                }
                if (session == null) {
                    phase = AiVoiceInputPhase.IDLE
                    latestOnRecordingChanged(false)
                    errorMessage = "Не удалось открыть микрофон"
                    return@launch
                }
                if (phase != AiVoiceInputPhase.RECORDING) {
                    withContext(Dispatchers.Default) { runCatching { session.abort() } }
                    return@launch
                }
                activeSession = session
                timerJob?.cancel()
                timerJob = scope.launch {
                    for (sec in 1..MAX_RECORDING_SECONDS) {
                        delay(1_000L)
                        elapsedSeconds = sec
                    }
                    if (activeSession != null && phase == AiVoiceInputPhase.RECORDING) {
                        finishAndTranscribe()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                phase = AiVoiceInputPhase.IDLE
                latestOnRecordingChanged(false)
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Не удалось открыть микрофон"
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            timerJob?.cancel()
            val session = activeSession
            activeSession = null
            if (session != null) {
                runCatching { session.abort() }
                latestOnRecordingChanged(false)
            }
        }
    }

    val isAvailable = nativeLauncher != null || (desktopMicReady && hasCloudStt && transcribeWav != null)

    return AiVoiceInputState(
        isAvailable = isAvailable,
        phase = phase,
        elapsedSeconds = elapsedSeconds,
        errorMessage = errorMessage,
        onToggle = {
            if (!isAvailable || phase == AiVoiceInputPhase.TRANSCRIBING) return@AiVoiceInputState
            if (nativeLauncher != null) {
                errorMessage = null
                nativeLauncher()
            } else if (phase == AiVoiceInputPhase.RECORDING) {
                finishAndTranscribe()
            } else {
                startDesktopCapture()
            }
        },
        onCancel = ::cancelCapture,
    )
}

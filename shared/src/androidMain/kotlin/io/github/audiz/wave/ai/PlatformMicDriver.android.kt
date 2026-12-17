package io.github.audiz.wave.ai

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

internal actual fun isDesktopMicAvailable(): Boolean = false

internal actual fun startDesktopMicSession(maxSeconds: Int): DesktopMicSession? = null

@Composable
internal actual fun rememberNativeSpeechLauncher(
    onText: (String) -> Unit,
    onError: (String) -> Unit,
    onActiveChanged: (Boolean) -> Unit,
): (() -> Unit)? {
    val context = LocalContext.current
    val latestOnText by rememberUpdatedState(onText)
    val latestOnError by rememberUpdatedState(onError)
    val latestOnActiveChanged by rememberUpdatedState(onActiveChanged)

    val isSupported = remember(context) {
        val probe = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        runCatching { context.packageManager.resolveActivity(probe, 0) != null }.getOrDefault(false)
    }
    if (!isSupported) return null

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        latestOnActiveChanged(false)
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val recognized = matches?.firstOrNull { !it.isNullOrBlank() }?.trim()
            if (!recognized.isNullOrEmpty()) {
                latestOnText(recognized)
            } else {
                latestOnError("Речь не распознана")
            }
        } else if (result.resultCode != Activity.RESULT_CANCELED) {
            latestOnError("Не удалось распознать речь")
        }
    }

    return remember(launcher) {
        {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Опишите волну голосом")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            try {
                latestOnActiveChanged(true)
                launcher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                latestOnActiveChanged(false)
                latestOnError("Голосовой ввод недоступен на устройстве")
            }
        }
    }
}

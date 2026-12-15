package org.trnx.music.handheld

import android.app.KeyguardManager
import android.content.*
import android.content.pm.PackageManager
import android.media.session.MediaSessionManager
import android.os.*
import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.lang.reflect.Proxy

private const val PERMISSION = "android.permission.SET_VOLUME_KEY_LONG_PRESS_LISTENER"

// Optional Android system API. ADB permission alone is insufficient on ROMs that
// restrict non-SDK interfaces. Never install an accessibility service or intercept short presses.
private val longPressApi by lazy {
    runCatching {
        val type = Class.forName("android.media.session.MediaSessionManager\$OnVolumeKeyLongPressListener")
        MediaSessionManager::class.java.getMethod("setOnVolumeKeyLongPressListener", type, Handler::class.java)
    }.getOrNull()
}

private fun Context.granted() = checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

@Composable
internal actual fun VolumeKeySettings(controls: HandheldControls) {
    val context = LocalContext.current
    val enabled = controls.config.lockedVolume
    val grant = context.granted()
    val available = grant && longPressApi != null
    Option("Переключать треки кнопками громкости при блокировке", enabled, enabled || available) {
        controls.update(controls.config.copy(lockedVolume = it))
    }
    Note(when {
        longPressApi == null -> "Прошивка не предоставляет доступ к удержанию кнопок громкости."
        !grant -> "Требуется разрешение через ADB. После выдачи откройте настройки заново.\n" +
            "adb shell pm grant ${context.packageName} $PERMISSION"
        LockedVolume.failed -> "Android не разрешил перехват удержания. Возможно, кнопки уже заняты другим плеером."
        else -> "Только во время воспроизведения. Удержание + переключает на следующий трек, − на предыдущий. " +
            "Короткое нажатие меняет громкость. В Android этот обработчик общий для всех плееров."
    })
}

@Composable
internal actual fun BindVolumeKeys(enabled: Boolean, previous: () -> Unit, next: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prev by rememberUpdatedState(previous)
    val following by rememberUpdatedState(next)
    DisposableEffect(context, enabled) {
        val listener = if (enabled && context.granted() && longPressApi != null) {
            VolumeListener(context) { forward -> if (forward) following() else prev() }
        } else null
        LockedVolume.listener = listener
        listener?.update(LockedVolume.playing)
        onDispose {
            listener?.close()
            if (LockedVolume.listener === listener) LockedVolume.listener = null
        }
    }
}

/** Media-session callbacks still run when Android has stopped the UI frame clock. */
object LockedVolume {
    internal var listener: VolumeListener? = null
    internal var playing = false
    internal var failed by mutableStateOf(false)

    fun playbackChanged(active: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { playbackChanged(active) }
            return
        }
        if (playing == active) return
        playing = active
        listener?.update(active)
    }
}

internal class VolumeListener(private val context: Context, private val skip: (Boolean) -> Unit) : BroadcastReceiver() {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val lock = context.getSystemService(KeyguardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var observing = false
    private var attached = false
    private var lastPress = -1L
    private val locked get() = power?.isInteractive == false || lock?.isKeyguardLocked == true

    fun update(active: Boolean) {
        if (active && !observing) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(this, filter)
            observing = true
        } else if (!active && observing) {
            context.unregisterReceiver(this)
            observing = false
        }
        attach(active && locked)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (observing) attach(locked && LockedVolume.playing)
    }

    fun close() = update(false)

    private fun attach(wanted: Boolean) {
        if (wanted == attached) return
        val api = longPressApi ?: return
        runCatching {
            val type = api.parameterTypes.first()
            val callback = if (!wanted) null else Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    "toString" -> "LockedVolume"
                    else -> {
                        val event = args?.firstOrNull() as? KeyEvent
                        if (event != null && event.action == KeyEvent.ACTION_DOWN && !event.isCanceled &&
                            event.downTime != lastPress && attached && observing && LockedVolume.playing && locked &&
                            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
                            lastPress = event.downTime
                            skip(event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
                        }
                        null
                    }
                }
            }
            api.invoke(manager, callback, main)
            attached = wanted
        }.also { LockedVolume.failed = it.isFailure }
    }
}

package org.trnx.music.handheld

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.abs

/** Use the active media route and let Android show its own volume panel. */
fun Context.adjustMediaVolume(direction: Int) {
    val audio = applicationContext.getSystemService(AudioManager::class.java) ?: return
    try {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    } catch (_: SecurityException) {
        // Device policy may disallow volume changes. Do not fall back to a second gain control.
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Composable
internal actual fun PadWindow(
    mode: PadMode,
    controls: Controls,
    cancel: () -> Unit,
    onBack: (() -> Unit)?,
    handle: (Stroke) -> Unit,
) {
    val view = LocalView.current
    val inputMode = LocalInputModeManager.current
    val handheld = LocalHandheldControls.current
    val activity = view.context.activity() ?: return
    val window = (view.parent as? DialogWindowProvider)?.window ?: activity.window
    val send by rememberUpdatedState(handle)
    val abort by rememberUpdatedState(cancel)
    val back by rememberUpdatedState(onBack)
    DisposableEffect(window, mode, controls) {
        val original = window.callback ?: return@DisposableEffect onDispose { }
        val pad = GamepadCallback(
            original, window, mode, controls, { send(it) }, { abort() },
            { handheld?.trackMenu },
            { inputMode.requestInputMode(InputMode.Keyboard) },
            @Suppress("DEPRECATION")
            { back?.invoke() ?: activity.onBackPressed() },
        )
        window.callback = pad
        onDispose {
            pad.reset()
            if (window.callback === pad) window.callback = original
        }
    }
}

// Install only on the current Handheld window. Forward native navigation through the
// original callback, so Compose keeps its own focus, text editing and click handling.
private class GamepadCallback(
    private val original: Window.Callback,
    private val window: Window,
    private val mode: PadMode,
    private val config: Controls,
    private val handle: (Stroke) -> Unit,
    private val cancel: () -> Unit,
    focusedMenu: () -> (() -> Unit)?,
    private val keyboardMode: () -> Unit,
    private val back: () -> Unit,
) : Window.Callback by original {
    private val lock = window.context.getSystemService(KeyguardManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val pressed = mutableMapOf<PadKey, Long>()
    private val axes = mutableSetOf<PadKey>()
    private val browser = mode == PadMode.Library || mode == PadMode.Overlay
    private var scrolling = 0
    private var volumeKey: PadKey? = null
    private val confirm = TrackConfirm(focusedMenu)
    private val openMenu = Runnable { if (!unavailable()) confirm.hold() }

    fun reset() {
        handler.removeCallbacksAndMessages(null)
        scrolling = 0
        volumeKey = null
        confirm.cancel()
        pressed.clear()
        axes.clear()
        cancel()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) reset()
        original.onWindowFocusChanged(hasFocus)
    }

    private fun unavailable(): Boolean {
        if (lock?.isKeyguardLocked == true || !window.decorView.hasWindowFocus()) return true
        return Build.VERSION.SDK_INT >= 30 && window.decorView.rootWindowInsets
            ?.isVisible(WindowInsets.Type.ime()) == true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = PadKey.fromCode(event.keyCode) ?: return original.dispatchKeyEvent(event)
        if (lock?.isKeyguardLocked == true) {
            reset()
            return true
        }
        if (unavailable() || event.isCanceled) {
            reset()
            return if (event.isCanceled) true else original.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            press(key, event.eventTime)
        } else if (event.action == KeyEvent.ACTION_UP) {
            release(key, event.eventTime)
        } else if (browser && key.arrow && key in pressed && key !in axes) {
            nativeKey(key.code, true, event.repeatCount)
        }
        return true
    }

    private fun nativeKey(code: Int, down: Boolean, repeat: Int = 0) {
        val now = SystemClock.uptimeMillis()
        original.dispatchKeyEvent(KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
            code, repeat, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD))
    }

    private fun press(key: PadKey, time: Long) {
        if (key in pressed) return
        pressed[key] = time
        if (mode != PadMode.Capture) keyboardMode()
        if (browser) {
            if (key.arrow) return nativeKey(key.code, true)
            when (config.action(key, true)) {
                Command.Accept -> {
                    // Delay only track clicks. Other controls keep their normal key-down behaviour.
                    if (confirm.begin()) {
                        handler.postDelayed(openMenu, ViewConfiguration.getLongPressTimeout().toLong())
                    } else nativeKey(KeyEvent.KEYCODE_DPAD_CENTER, true)
                    return
                }
                Command.Back -> return
                Command.PageUp -> return scroll(-1, page = true)
                Command.PageDown -> return scroll(1, page = true)
                else -> Unit
            }
        }
        if (mode == PadMode.Player) {
            when (config.action(key, false)) {
                Command.Louder, Command.Quieter -> {
                    handler.removeCallbacks(repeatVolume)
                    volumeKey = key
                    adjustVolume(key)
                    handler.postDelayed(repeatVolume, 350)
                    return
                }
                else -> Unit
            }
        }
        handle(Stroke(key, true, 0))
    }

    private fun release(key: PadKey, time: Long) {
        val start = pressed.remove(key) ?: return // orphan up after a dialog or mode switch
        if (key == volumeKey) {
            handler.removeCallbacks(repeatVolume)
            volumeKey = null
            return
        }
        if (browser) {
            if (key.arrow) return nativeKey(key.code, false)
            when (config.action(key, true)) {
                Command.Accept -> {
                    handler.removeCallbacks(openMenu)
                    if (confirm.pending) {
                        if (time - start >= ViewConfiguration.getLongPressTimeout()) confirm.hold()
                        if (!confirm.release()) return
                        nativeKey(KeyEvent.KEYCODE_DPAD_CENTER, true)
                    }
                    return nativeKey(KeyEvent.KEYCODE_DPAD_CENTER, false)
                }
                Command.Back -> return back()
                Command.PageUp, Command.PageDown -> return
                else -> Unit
            }
        }
        handle(Stroke(key, false, (time - start).coerceAtLeast(0)))
    }

    private fun adjustVolume(key: PadKey) {
        val raise = config.action(key, false) == Command.Louder
        window.context.adjustMediaVolume(if (raise) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER)
    }

    private val repeatVolume = object : Runnable {
        override fun run() {
            val key = volumeKey ?: return
            if (unavailable()) return reset()
            adjustVolume(key)
            handler.postDelayed(this, 120)
        }
    }

    // Mouse wheel events work with both LazyColumn and verticalScroll, including nested lists.
    private fun scroll(direction: Int, page: Boolean) {
        val view = window.decorView
        val now = SystemClock.uptimeMillis()
        val distance = if (page) view.height * .65f / ViewConfiguration.get(view.context)
            .scaledVerticalScrollFactor.coerceAtLeast(1f) else 1f
        val coord = MotionEvent.PointerCoords().apply {
            x = view.width * if (mode == PadMode.Library && view.width > view.height) .75f else .5f
            y = view.height * if (mode == PadMode.Library) .72f else .6f
            setAxisValue(MotionEvent.AXIS_VSCROLL, -direction * distance)
        }
        val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(pointer),
            arrayOf(coord), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try {
            original.dispatchGenericMotionEvent(event)
        } finally {
            event.recycle()
        }
    }

    private val repeatMotion = object : Runnable {
        override fun run() {
            if (unavailable()) return reset()
            if (scrolling != 0) scroll(scrolling, page = false)
            axes.filter { it.arrow }.forEach { nativeKey(it.code, true, 1) }
            if (scrolling != 0 || axes.any { it.arrow }) handler.postDelayed(this, 100)
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.action != MotionEvent.ACTION_MOVE) {
            return original.dispatchGenericMotionEvent(event)
        }
        if (unavailable()) {
            reset()
            return lock?.isKeyguardLocked == true || original.dispatchGenericMotionEvent(event)
        }
        fun axis(id: Int) = event.getAxisValue(id)
        fun update(key: PadKey, value: Float) {
            if (value >= .60f && axes.add(key)) press(key, event.eventTime)
            if (value <= .35f && axes.remove(key)) release(key, event.eventTime)
        }
        // Some firmwares report both a trigger axis and its digital key.
        update(PadKey.L2, maxOf(axis(MotionEvent.AXIS_LTRIGGER), axis(MotionEvent.AXIS_BRAKE)))
        update(PadKey.R2, maxOf(axis(MotionEvent.AXIS_RTRIGGER), axis(MotionEvent.AXIS_GAS)))
        val wasRepeating = scrolling != 0 || axes.any { it.arrow }
        val x = axis(MotionEvent.AXIS_HAT_X).takeIf { it != 0f } ?: axis(MotionEvent.AXIS_X)
        val y = axis(MotionEvent.AXIS_HAT_Y).takeIf { it != 0f } ?: axis(MotionEvent.AXIS_Y)
        update(PadKey.Left, -x)
        update(PadKey.Right, x)
        update(PadKey.Up, -y)
        update(PadKey.Down, y)
        if (browser) {
            val value = axis(MotionEvent.AXIS_RZ).takeIf { it != 0f } ?: axis(MotionEvent.AXIS_RY)
            val direction = if (abs(value) < .45f) 0 else if (value > 0) 1 else -1
            if (direction != scrolling && direction != 0) scroll(direction, page = false)
            scrolling = direction
            val repeating = scrolling != 0 || axes.any { it.arrow }
            if (!repeating) handler.removeCallbacks(repeatMotion)
            if (repeating && !wasRepeating) handler.postDelayed(repeatMotion, if (scrolling == 0) 360 else 100)
        }
        return true
    }
}

// DropdownMenu owns a popup window outside the activity callback. Translate only new
// presses here so the release that opened the menu cannot choose its first item.
actual fun Modifier.handheldTrackMenu(onDismiss: () -> Unit): Modifier = composed {
    val config = LocalHandheldControls.current?.config ?: return@composed this
    val view = LocalView.current
    val pressed = remember(config) { mutableSetOf<PadKey>() }
    onPreviewKeyEvent { composeEvent ->
        val event = composeEvent.nativeKeyEvent
        val key = PadKey.fromCode(event.keyCode) ?: return@onPreviewKeyEvent false
        val action = config.action(key, true)
        if (action != Command.Accept && action != Command.Back) return@onPreviewKeyEvent false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) pressed.add(key)
            KeyEvent.ACTION_UP -> if (pressed.remove(key) && !event.isCanceled) {
                if (action == Command.Back) onDismiss()
                else {
                    view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                }
            }
        }
        true
    }.handheldFocusGroup(active = true)
}

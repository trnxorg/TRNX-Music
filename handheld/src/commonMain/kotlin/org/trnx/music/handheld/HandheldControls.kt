package org.trnx.music.handheld

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

class HandheldControls(initial: String?, private val save: (String) -> Unit) {
    internal var libraryEntry: FocusRequester? = null
    internal var returnToHomeRow: String? = null
    internal var trackMenu: (() -> Unit)? = null
    internal var config by mutableStateOf(Controls.decode(initial))
        private set

    internal fun update(value: Controls) {
        config = value
        save(value.encode())
    }
}

val LocalHandheldControls = staticCompositionLocalOf<HandheldControls?> { null }

/** Register only the focused playable row. A recycled row must never inherit a pending hold. */
@Composable
fun HandheldTrackActions(focused: Boolean, expanded: MutableState<Boolean>) {
    val controls = LocalHandheldControls.current ?: return
    if (!focused || !LocalWindowInfo.current.isWindowFocused) return
    DisposableEffect(controls, expanded) {
        val open = { expanded.value = true }
        controls.trackMenu = open
        onDispose {
            if (controls.trackMenu === open) controls.trackMenu = null
        }
    }
}

expect fun Modifier.handheldTrackMenu(onDismiss: () -> Unit): Modifier

data class HandheldPlayback(
    val track: String?,
    val position: Long,
    val duration: Long,
    val playing: Boolean,
    val liked: Boolean,
    val play: () -> Unit,
    val previous: () -> Unit,
    val next: () -> Unit,
    val seek: (Long) -> Unit,
    val like: (() -> Unit)?,
    val versions: (() -> Unit)?,
    val settings: (() -> Unit)?,
    val queue: (() -> Unit)?,
    val canPlayPause: Boolean = true,
    val canGoBack: Boolean = true,
    val canGoForward: Boolean = true,
)

internal enum class PadMode { Player, Library, Overlay, Capture }

internal data class Stroke(val key: PadKey, val down: Boolean, val elapsedMs: Long)

@Composable
internal expect fun PadWindow(
    mode: PadMode,
    controls: Controls,
    cancel: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    handle: (Stroke) -> Unit,
)

@Composable
internal expect fun VolumeKeySettings(controls: HandheldControls)

@Composable
internal expect fun BindVolumeKeys(enabled: Boolean, previous: () -> Unit, next: () -> Unit)

@Composable
internal fun playerInput(
    controls: Controls,
    playback: HandheldPlayback,
    panelOpen: Boolean,
    blocked: Boolean,
    setPanel: (Boolean) -> Unit,
): Long? {
    val player by rememberUpdatedState(playback)
    val mode = when {
        blocked -> PadMode.Overlay
        panelOpen -> PadMode.Library
        else -> PadMode.Player
    }
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Long?>(null) }
    var skip by remember { mutableStateOf<Pair<PadKey, SkipPress>?>(null) }
    var seekJob by remember { mutableStateOf<Job?>(null) }

    fun cancel() {
        seekJob?.cancel()
        skip = null
        preview = null
    }

    DisposableEffect(mode, playback.track, controls) {
        onDispose { cancel() }
    }
    BindVolumeKeys(controls.lockedVolume, playback.previous, playback.next)
    PadWindow(mode, controls, cancel = ::cancel) { event ->
        if (blocked) return@PadWindow
        val action = controls.action(event.key, panelOpen) ?: return@PadWindow
        val direction = action.skipDirection
        when {
            direction != 0 -> {
                if (event.down) {
                    seekJob?.cancel()
                    preview = null
                    val press = SkipPress(TrackPosition(player.track, player.position, player.duration), direction, controls)
                    skip = event.key to press
                    if (controls.holdSeek && player.duration > 0) {
                        val start = TimeSource.Monotonic.markNow()
                        seekJob = scope.launch {
                            delay(HOLD_MS)
                            while (true) {
                                preview = press.preview(start.elapsedNow().inWholeMilliseconds)
                                delay(40)
                            }
                        }
                    }
                } else if (skip?.first == event.key) {
                    seekJob?.cancel()
                    val result = skip?.second?.release(event.elapsedMs, player.track)
                    skip = null
                    preview = null
                    when (result) {
                        is SkipResult.Seek -> player.seek(result.millis)
                        is SkipResult.Jump -> if (result.direction > 0) player.next() else player.previous()
                        null -> Unit
                    }
                }
            }
            !event.down -> when (action) {
                Command.Play, Command.PanelPlay -> player.play()
                Command.Like -> player.like?.invoke()
                Command.Library -> setPanel(true)
                Command.Collapse -> setPanel(false)
                Command.Versions -> player.versions?.invoke()
                Command.Settings, Command.PanelSettings -> player.settings?.invoke()
                Command.Queue, Command.PanelQueue -> player.queue?.invoke()
                Command.Forward, Command.Rewind -> if (player.duration > 0) {
                    val delta = if (action == Command.Forward) 15_000L else -15_000L
                    player.seek((player.position + delta).coerceIn(0, player.duration))
                }
                else -> Unit
            }
        }
    }
    return preview
}

/** Keep the library key map when the content is an Android browser. */
@Composable
fun HandheldBrowserInput(
    back: () -> Unit,
    close: () -> Unit,
    toggle: () -> Unit,
    previous: () -> Unit,
    next: () -> Unit,
) {
    val config = LocalHandheldControls.current?.config ?: return
    PadWindow(PadMode.Overlay, config, onBack = back) { event ->
        if (!event.down) when (config.action(event.key, true)) {
            Command.PanelPlay -> toggle()
            Command.PanelPrevious -> previous()
            Command.PanelNext -> next()
            Command.Collapse -> close()
            else -> Unit
        }
    }
}

@Composable
fun HandheldDialogInput(
    onBack: () -> Unit,
    onDownload: (() -> Unit)? = null,
    onToggleAll: (() -> Unit)? = null,
    allSelected: Boolean = false,
) {
    val config = LocalHandheldControls.current?.config ?: return
    PadWindow(PadMode.Overlay, config, onBack = onBack) { event ->
        if (!event.down) when (config.action(event.key, true)) {
            Command.PanelPlay -> onDownload?.invoke()
            Command.Collapse -> onToggleAll?.invoke()
            else -> Unit
        }
    }
    if (config.hints && onToggleAll != null) {
        PadHints(config, buildList {
            add(Command.Accept to "Выбрать")
            add(Command.Back to "Назад")
            if (onDownload != null) add(Command.PanelPlay to "Скачать")
            add(Command.Collapse to if (allSelected) "Снять все" else "Выбрать все")
        })
    }
}

package org.trnx.music.handheld

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.*
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HandheldLayout(
    isPanelOpen: Boolean,
    onPanelOpenChange: (Boolean) -> Unit,
    playback: HandheldPlayback,
    blocked: Boolean,
    modifier: Modifier = Modifier,
    player: @Composable (modifier: Modifier, split: Boolean, preview: Long?) -> Unit,
    content: @Composable () -> Unit,
) {
    val config = LocalHandheldControls.current?.config ?: Controls(hints = false)
    // Keep an opened browser mounted so even a nested lazy list retains its focused row.
    // While collapsed it is neither measured nor placed and receives no pointer input.
    var openedOnce by remember { mutableStateOf(isPanelOpen) }
    if (isPanelOpen) SideEffect { openedOnce = true }
    val preview = playerInput(config, playback, isPanelOpen, blocked, onPanelOpenChange)
    val noFocus = Modifier.focusProperties { canFocus = false }
    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val horizontal = canSplitHorizontally(maxWidth, maxHeight)
            val playerBounds = when {
                !isPanelOpen -> Modifier.fillMaxSize().padding(end = 57.dp)
                horizontal -> Modifier.fillMaxHeight().fillMaxWidth(.5f)
                else -> Modifier.fillMaxWidth().fillMaxHeight(.5f)
            }
            player(playerBounds.then(noFocus), isPanelOpen, preview)
            if (!isPanelOpen) {
                Row(Modifier.align(Alignment.CenterEnd).fillMaxHeight()) {
                    VerticalDivider()
                    LibraryHandle { onPanelOpenChange(true) }
                }
            } else if (horizontal) {
                VerticalDivider(Modifier.align(Alignment.Center))
            } else {
                HorizontalDivider(Modifier.align(Alignment.Center))
            }
            if (openedOnce || isPanelOpen) {
                val bounds = when {
                    !isPanelOpen -> Modifier.layout { _, _ -> layout(0, 0) {} }
                    horizontal -> Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(.5f).padding(start = 1.dp)
                    else -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.5f).padding(top = 1.dp)
                }
                val panelHeight = if (horizontal) maxHeight else maxHeight / 2
                LibraryPanel(bounds, isPanelOpen, blocked, useCompactSearch(panelHeight), content)
                if (isPanelOpen) {
                    // Keep the floating control over the gutter, outside the scrolling rows.
                    CollapseLibraryButton(
                        modifier = Modifier.align(if (horizontal) Alignment.BottomCenter else Alignment.CenterStart),
                        onCollapse = { onPanelOpenChange(false) },
                    )
                }
            }
        }
        if (config.hints && !blocked) {
            val play = if (playback.playing) "Пауза" else "Играть"
            val previous = if (isPanelOpen) Command.PanelPrevious else Command.Previous
            val next = if (isPanelOpen) Command.PanelNext else Command.Next
            PadHints(config, buildList {
                if (isPanelOpen) {
                    add(Command.Accept to "Выбрать")
                    add(Command.Back to "Назад")
                    if (playback.canPlayPause) add(Command.PanelPlay to play)
                    add(Command.Collapse to "Свернуть")
                } else {
                    if (playback.canPlayPause) add(Command.Play to play)
                    if (playback.like != null) add(Command.Like to if (playback.liked) "Убрать лайк" else "Лайк")
                    add(Command.Library to "Медиатека")
                    if (playback.versions != null) add(Command.Versions to "Версии")
                }
                if (playback.canGoBack && !playback.canGoForward) add(previous to "Предыдущий")
                if (playback.canGoForward && !playback.canGoBack) add(next to "Следующий")
            }, if (playback.canGoBack && playback.canGoForward) previous to next else null)
        }
    }
}

@Composable
internal fun PadHints(config: Controls, items: List<Pair<Command, String>>, tracks: Pair<Command, Command>? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainer, contentColor = colors.onSurfaceVariant) {
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 26.dp), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 440.dp
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                for ((command, title) in items) {
                    Hint(config, command, title, compact)
                }
                if (tracks != null && !compact) Hint(config, tracks.first, "Треки", false, tracks.second)
            }
        }
    }
}

@Composable
private fun Hint(config: Controls, command: Command, title: String, compact: Boolean, second: Command? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ButtonLegend(config, command)
        if (second != null) {
            Spacer(Modifier.width(2.dp))
            ButtonLegend(config, second)
        }
        Spacer(Modifier.width(5.dp))
        Text(title, fontSize = if (compact) 10.sp else 12.sp, lineHeight = 15.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ButtonLegend(config: Controls, command: Command) {
    val key = config.key(command)
    val color = MaterialTheme.colorScheme.primary
    val round = key.arrow || key in PadKey.East..PadKey.West
    val shape = if (round) CircleShape else RoundedCornerShape(5.dp)
    val icon = when (key) {
        PadKey.Left -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
        PadKey.Right -> Icons.AutoMirrored.Filled.KeyboardArrowRight
        PadKey.Up -> Icons.Filled.KeyboardArrowUp
        PadKey.Down -> Icons.Filled.KeyboardArrowDown
        else -> null
    }
    Box(
        (if (round) Modifier.size(18.dp) else Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp))
            .border(1.dp, color.copy(alpha = .8f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, Modifier.fillMaxSize().padding(1.dp), tint = color)
        else ButtonLabel(config.label(key), color)
    }
}

@Composable
internal expect fun ButtonLabel(label: String, color: Color)

@Composable
private fun LibraryHandle(onOpen: () -> Unit) {
    val currentOnOpen by rememberUpdatedState(onOpen)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1 else 1
    Column(
        modifier = Modifier.width(56.dp).fillMaxHeight()
            .pointerInput(direction) {
                val threshold = 24.dp.toPx()
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = { if (distance * direction >= threshold) currentOnOpen() },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        distance += amount
                    },
                )
            }
            .focusProperties { canFocus = false }
            .clickable(role = Role.Button, onClickLabel = "Открыть медиатеку", onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(32.dp))
        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Медиатека", Modifier.size(24.dp))
    }
}

// Keep list focus while collapsed, but detach text input from the hidden panel.
val LocalLibraryVisible = compositionLocalOf { true }
val LocalCompactSearch = compositionLocalOf { false }

@Composable
private fun LibraryPanel(
    modifier: Modifier,
    open: Boolean,
    blocked: Boolean,
    compactSearch: Boolean,
    content: @Composable () -> Unit,
) {
    Box(modifier.clipToBounds()) {
        val focusGuard = if (blocked) Modifier.focusProperties { canFocus = false } else Modifier
        Box(Modifier.fillMaxSize().then(focusGuard)
            .handheldFocusGroup(open && !blocked, library = true)
        ) {
            CompositionLocalProvider(
                LocalLibraryVisible provides (open && !blocked),
                LocalCompactSearch provides compactSearch,
                content = content,
            )
        }
    }
}

@Composable
private fun CollapseLibraryButton(modifier: Modifier, onCollapse: () -> Unit) {
    Box(
        modifier.size(44.dp)
            .focusProperties { canFocus = false }
            .clickable(role = Role.Button, onClickLabel = "Свернуть медиатеку", onClick = onCollapse)
            .pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shadowElevation = 3.dp,
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Свернуть медиатеку",
                Modifier.size(28.dp).padding(4.dp))
        }
    }
}

// A track list replaces the home screen. A library dialog keeps it in the composition
// but temporarily blocks it. Restore the selected shortcut in either case.
@Composable
fun Modifier.handheldHomeAction(title: String, onClick: () -> Unit): Modifier {
    val controls = LocalHandheldControls.current ?: return clickable(role = Role.Button, onClick = onClick)
    val requester = remember { FocusRequester() }
    val active = LocalLibraryVisible.current && LocalWindowInfo.current.isWindowFocused
    val input = LocalInputModeManager.current
    LaunchedEffect(active, title) {
        if (active && controls.returnToHomeRow == title) {
            controls.returnToHomeRow = null
            if (input.inputMode == InputMode.Keyboard) {
                withFrameNanos { }
                requester.requestFocus()
            }
        }
    }
    return focusRequester(requester).clickable(role = Role.Button) {
        controls.returnToHomeRow = title
        onClick()
    }
}

// The search field remains composed while the panel is collapsed. Reuse its
// source button as the entry point without opening the software keyboard.
@Composable
fun HandheldLibraryEntry(requester: FocusRequester) {
    val controls = LocalHandheldControls.current ?: return
    DisposableEffect(controls, requester) {
        controls.libraryEntry = requester
        onDispose {
            if (controls.libraryEntry === requester) controls.libraryEntry = null
        }
    }
}

@Composable
fun Modifier.handheldFocusGroup(active: Boolean, library: Boolean = false): Modifier {
    val controls = LocalHandheldControls.current ?: return this
    val entry = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val navigate = active && LocalWindowInfo.current.isWindowFocused &&
        LocalInputModeManager.current.inputMode == InputMode.Keyboard
    // Wait for placement. A retained list row has priority on re-entry.
    LaunchedEffect(navigate, hasFocus) {
        if (navigate && !hasFocus) {
            withFrameNanos { }
            if (!hasFocus) {
                val preferred = if (library) controls.libraryEntry else null
                if (preferred?.requestFocus() != true) entry.requestFocus()
            }
        }
    }
    return focusRequester(entry).onFocusChanged { hasFocus = it.hasFocus }.focusGroup()
}

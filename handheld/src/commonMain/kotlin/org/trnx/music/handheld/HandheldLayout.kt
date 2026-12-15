package org.trnx.music.handheld

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
fun HandheldLayout(
    isPanelOpen: Boolean,
    onPanelOpenChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    player: @Composable (modifier: Modifier, split: Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val panelState = rememberSaveableStateHolder()
    val panel: @Composable (Modifier) -> Unit = { bounds ->
        LibraryPanel(bounds, onCollapse = { onPanelOpenChange(false) }) {
            panelState.SaveableStateProvider("handheldBrowser", content)
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        when {
            !isPanelOpen -> Row(Modifier.fillMaxSize()) {
                player(Modifier.weight(1f).fillMaxHeight(), false)
                VerticalDivider()
                LibraryHandle { onPanelOpenChange(true) }
            }
            canSplitHorizontally(maxWidth, maxHeight) -> Row(Modifier.fillMaxSize()) {
                player(Modifier.weight(1f).fillMaxHeight(), true)
                VerticalDivider()
                panel(Modifier.weight(1f).fillMaxHeight())
            }
            else -> Column(Modifier.fillMaxSize()) {
                player(Modifier.weight(1f).fillMaxWidth(), true)
                HorizontalDivider()
                panel(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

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
            .clickable(role = Role.Button, onClickLabel = "Открыть медиатеку", onClick = onOpen)
            .pointerHoverIcon(PointerIcon.Hand),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, Modifier.size(32.dp))
        Icon(Icons.AutoMirrored.Filled.FormatListBulleted, "Медиатека", Modifier.size(24.dp))
    }
}

@Composable
private fun LibraryPanel(modifier: Modifier, onCollapse: () -> Unit, content: @Composable () -> Unit) {
    Column(modifier.clipToBounds()) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) { content() }
        OutlinedButton(
            onClick = onCollapse,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(48.dp)
                .pointerHoverIcon(PointerIcon.Hand),
            contentPadding = PaddingValues(horizontal = 16.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Свернуть панель", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

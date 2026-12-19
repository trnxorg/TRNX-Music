package io.github.audiz.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import io.github.audiz.player.UpNextEntry
import io.github.audiz.player.UpNextState
import kotlinx.coroutines.isActive

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpNextDialog(
    state: UpNextState,
    currentTrackTitle: String,
    continuationTitle: String,
    hasPlaybackQueue: Boolean,
    onMoveTo: (fromIndex: Int, toIndex: Int) -> Unit,
    onFinishReorder: () -> Unit,
    onMoveBy: (entryKey: Long, delta: Int) -> Unit,
    onRemove: (entryKey: Long) -> Unit,
    onClear: () -> Unit,
    onOpenPlaylist: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        org.trnx.music.handheld.HandheldDialogInput(onBack = onDismiss)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
            val compact = maxWidth < 540.dp
            val contentPadding = if (compact) 10.dp else 12.dp
            val narrowRows = maxWidth - contentPadding * 2 < 360.dp
            Card(Modifier.widthIn(max = 620.dp).fillMaxWidth().heightIn(max = maxHeight * 0.9f)) {
                Column(Modifier.appWallpaper().padding(contentPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Далее · ${state.pending.size}",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                            Icon(Icons.Default.Close, "Закрыть")
                        }
                    }
                    Text(
                        "Сейчас: ${currentTrackTitle.ifBlank { "Ничего не играет" }}",
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        if (state.pending.size > 1) "Треки играют по порядку · перетащите за значок ≡"
                        else "Треки очереди играют по порядку",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.pending.isEmpty()) {
                        Text(
                            "Очередь пуста. Выберите «В очередь» в меню трека.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        val listState = rememberLazyListState()
                        val visibleTrackIndices by listState.rememberVisiblePlaylistTrackIndices()
                        val density = LocalDensity.current
                        val canReorder = state.pending.size > 1
                        val reorderState = remember(listState) {
                            UpNextReorderState(
                                listState = listState,
                                onMove = onMoveTo,
                                onDragFinished = onFinishReorder,
                            )
                        }

                        LaunchedEffect(state.pending) {
                            reorderState.cancelIfMissing(state.pending)
                        }

                        LaunchedEffect(reorderState.draggedKey) {
                            if (reorderState.draggedKey == null) return@LaunchedEffect
                            val edgeZonePx = with(density) { 56.dp.toPx() }
                            val maxSpeedPxPerSec = with(density) { 520.dp.toPx() }
                            var lastFrameNanos = 0L
                            while (isActive && reorderState.draggedKey != null) {
                                withFrameNanos { frameNanos ->
                                    if (lastFrameNanos != 0L) {
                                        val dtSec = ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                        val delta = reorderState.computeAutoScrollDelta(dtSec, edgeZonePx, maxSpeedPxPerSec)
                                        if (delta != 0f) {
                                            val consumed = listState.dispatchRawDelta(delta)
                                            if (consumed != 0f) {
                                                reorderState.onAutoScrolled()
                                            }
                                        }
                                    }
                                    lastFrameNanos = frameNanos
                                }
                            }
                        }

                        LazyColumn(Modifier.weight(1f, fill = false), state = listState) {
                            itemsIndexed(state.pending, key = { _, entry -> entry.key }) { index, entry ->
                                val loadThumbnail by remember(index, listState) {
                                    derivedStateOf { index in visibleTrackIndices }
                                }
                                val isDragging = reorderState.draggedKey == entry.key
                                val elevationPx = with(density) { 8.dp.toPx() }
                                val itemModifier = if (isDragging) {
                                    Modifier
                                        .zIndex(1f)
                                        .graphicsLayer {
                                            translationY = reorderState.draggedOffsetY
                                            scaleX = 1.015f
                                            scaleY = 1.015f
                                            shadowElevation = elevationPx
                                        }
                                } else {
                                    Modifier.animateItem()
                                }
                                val longPressDragModifier = if (canReorder) {
                                    Modifier.pointerInput(entry.key) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { reorderState.startDrag(entry.key) },
                                            onDragEnd = { reorderState.finishDrag() },
                                            onDragCancel = { reorderState.finishDrag() },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                reorderState.dragBy(dragAmount.y)
                                            },
                                        )
                                    }
                                } else {
                                    Modifier
                                }

                                PlaylistTrackRow(
                                    track = entry.track,
                                    artists = entry.track.artists.joinToString { it.name },
                                    loadThumbnail = loadThumbnail,
                                    isFirst = index == 0,
                                    isLast = index == state.pending.lastIndex,
                                    isActive = isDragging,
                                    isPlaying = false,
                                    chartPosition = null,
                                    narrow = narrowRows,
                                    onActivate = null,
                                    onAddToPlaylist = null,
                                    onQueue = null,
                                    onRemove = null,
                                    modifier = itemModifier.then(longPressDragModifier),
                                    leadingContent = if (canReorder) {
                                        {
                                            Box(
                                                modifier = Modifier
                                                    .size(width = 36.dp, height = 44.dp)
                                                    .pointerHoverIcon(PointerIcon.Hand)
                                                    .pointerInput(entry.key) {
                                                        detectVerticalDragGestures(
                                                            onDragStart = { reorderState.startDrag(entry.key) },
                                                            onDragEnd = { reorderState.finishDrag() },
                                                            onDragCancel = { reorderState.finishDrag() },
                                                            onVerticalDrag = { change, dragAmount ->
                                                                change.consume()
                                                                reorderState.dragBy(dragAmount)
                                                            },
                                                        )
                                                    },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.DragHandle,
                                                    contentDescription = "Перетащить трек",
                                                    tint = if (isDragging) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                                    },
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    extraMenuItems = { dismiss ->
                                        DropdownMenuItem(
                                            text = { Text("Переместить раньше", maxLines = 1) },
                                            leadingIcon = { Icon(Icons.Default.ArrowUpward, contentDescription = null) },
                                            enabled = index > 0,
                                            onClick = {
                                                dismiss()
                                                onMoveBy(entry.key, -1)
                                            },
                                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Переместить позже", maxLines = 1) },
                                            leadingIcon = { Icon(Icons.Default.ArrowDownward, contentDescription = null) },
                                            enabled = index < state.pending.lastIndex,
                                            onClick = {
                                                dismiss()
                                                onMoveBy(entry.key, 1)
                                            },
                                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Убрать из очереди", maxLines = 1) },
                                            leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                                            onClick = {
                                                dismiss()
                                                onRemove(entry.key)
                                            },
                                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                                        )
                                    },
                                )
                            }
                        }
                    }
                    Text(
                        "Затем: ${continuationTitle.ifBlank { "исходный плейлист" }}",
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onClear,
                            enabled = state.pending.isNotEmpty(),
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        ) { Text("Очистить очередь") }
                        if (hasPlaybackQueue) {
                            TextButton(onClick = onOpenPlaylist, modifier = Modifier.pointerHoverIcon(PointerIcon.Hand)) {
                                Text("Исходный плейлист")
                            }
                        }
                    }
                }
            }
        }
    }
}

private class UpNextReorderState(
    private val listState: LazyListState,
    private val onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    private val onDragFinished: () -> Unit,
) {
    var draggedKey by mutableStateOf<Long?>(null)
        private set

    var draggedOffsetY by mutableFloatStateOf(0f)
        private set

    private var didMove = false

    fun startDrag(key: Long) {
        draggedKey = key
        draggedOffsetY = 0f
        didMove = false
    }

    fun dragBy(deltaY: Float) {
        if (draggedKey == null) return
        draggedOffsetY += deltaY
        checkSwap()
    }

    fun onAutoScrolled() {
        if (draggedKey == null) return
        checkSwap()
    }

    fun finishDrag() {
        if (draggedKey == null) return
        val moved = didMove
        draggedKey = null
        draggedOffsetY = 0f
        didMove = false
        if (moved) {
            onDragFinished()
        }
    }

    fun cancelIfMissing(entries: List<UpNextEntry>) {
        val key = draggedKey ?: return
        if (entries.none { it.key == key }) {
            draggedKey = null
            draggedOffsetY = 0f
            didMove = false
        }
    }

    fun computeAutoScrollDelta(dtSec: Float, edgeZonePx: Float, maxSpeedPxPerSec: Float): Float {
        val key = draggedKey ?: return 0f
        val layoutInfo = listState.layoutInfo
        val dragged = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
        val top = dragged.offset + draggedOffsetY
        val bottom = top + dragged.size
        val viewportStart = layoutInfo.viewportStartOffset.toFloat()
        val viewportEnd = layoutInfo.viewportEndOffset.toFloat()

        return when {
            top < viewportStart + edgeZonePx && listState.canScrollBackward -> {
                val factor = ((viewportStart + edgeZonePx - top) / edgeZonePx).coerceIn(0f, 1f)
                -maxSpeedPxPerSec * factor * dtSec
            }
            bottom > viewportEnd - edgeZonePx && listState.canScrollForward -> {
                val factor = ((bottom - (viewportEnd - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1f)
                maxSpeedPxPerSec * factor * dtSec
            }
            else -> 0f
        }
    }

    private fun checkSwap() {
        val key = draggedKey ?: return
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val dragged = visibleItems.firstOrNull { it.key == key } ?: return
        val draggedCenter = dragged.offset + draggedOffsetY + dragged.size / 2f
        val target = visibleItems.firstOrNull { item ->
            item.key != key && draggedCenter in item.offset.toFloat()..(item.offset + item.size).toFloat()
        } ?: return

        if (target.index == dragged.index) return

        val newSlotOffset = if (target.index > dragged.index) {
            target.offset + target.size - dragged.size
        } else {
            target.offset
        }
        draggedOffsetY -= (newSlotOffset - dragged.offset)
        didMove = true
        onMove(dragged.index, target.index)

        if (dragged.index == 0 || target.index == 0) {
            listState.requestScrollToItem(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
            )
        }
    }
}

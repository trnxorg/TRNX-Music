package io.github.audiz.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.publicationKey
import kotlinx.coroutines.delay

internal fun FullTrackInfo.canSelectForDownload() = id.isNotBlank() && !id.startsWith("spotify:")

internal class TrackDownloadSelection {
    var active by mutableStateOf(false)
        private set
    private val keys = mutableStateMapOf<String, Unit>()

    fun open() { active = true }
    fun close() {
        active = false
        keys.clear()
    }

    fun clear() = keys.clear()
    fun contains(track: FullTrackInfo) = track.id.publicationKey() in keys
    fun toggle(track: FullTrackInfo) = set(track, !contains(track))

    private fun set(track: FullTrackInfo, select: Boolean) {
        if (!track.canSelectForDownload()) return
        val id = track.id.publicationKey()
        if (select) keys[id] = Unit else keys.remove(id)
    }

    fun range(tracks: List<FullTrackInfo>, from: Int, to: Int, select: Boolean) {
        for (i in minOf(from, to)..maxOf(from, to)) tracks.getOrNull(i)?.let { set(it, select) }
    }

    fun selected(tracks: List<FullTrackInfo>) = tracks.filter(::contains).distinctBy { it.id.publicationKey() }

    fun first(tracks: List<FullTrackInfo>, count: Int) {
        clear()
        for (track in tracks) {
            if (keys.size >= count) break
            set(track, true)
        }
    }
}

@Composable
internal fun TrackSelectionBar(
    selection: TrackDownloadSelection,
    tracks: List<FullTrackInfo>,
    canDownload: Boolean,
    onDownload: (List<FullTrackInfo>) -> Unit,
) {
    val selected = selection.selected(tracks)
    val batch = tracks.asSequence().filter { it.canSelectForDownload() }
        .distinctBy { it.id.publicationKey() }.take(20).count()
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (batch > 1) {
            TextButton(onClick = { selection.first(tracks, batch) }) { Text("Первые $batch") }
        }
        TextButton(onClick = selection::clear, enabled = selected.isNotEmpty()) { Text("Сбросить") }
        Button(
            enabled = selected.isNotEmpty() && canDownload,
            onClick = {
                onDownload(selected)
                selection.close()
            },
        ) { Text("Скачать (${selected.size})") }
    }
}

@Composable
internal fun Modifier.trackSelectionDrag(
    selection: TrackDownloadSelection,
    state: LazyListState,
    tracks: List<FullTrackInfo>,
    firstTrackIndex: Int,
): Modifier {
    if (!selection.active) return this
    val current by rememberUpdatedState(tracks)
    val density = LocalDensity.current
    val edge = with(density) { 52.dp.toPx() }
    val step = with(density) { 9.dp.toPx() }
    var y by remember(state) { mutableStateOf<Float?>(null) }
    var last by remember(state) { mutableStateOf<Int?>(null) }
    var target by remember(state) { mutableStateOf(false) }

    fun indexAt(position: Float): Int? {
        val layout = state.layoutInfo
        val offset = position.coerceIn(0f, layout.viewportSize.height.toFloat()) + layout.viewportStartOffset
        val item = layout.visibleItemsInfo.firstOrNull { offset >= it.offset && offset < it.offset + it.size }
        return item?.index?.minus(firstTrackIndex)?.takeIf { it in current.indices }
    }

    fun extend(position: Float) {
        val previous = last ?: return
        val index = indexAt(position) ?: return
        if (previous != index) selection.range(current, previous, index, target)
        last = index
    }

    LaunchedEffect(state, firstTrackIndex, y) {
        val position = y ?: return@LaunchedEffect
        val delta = when {
            position < edge -> -step
            position > state.layoutInfo.viewportSize.height - edge -> step
            else -> return@LaunchedEffect
        }
        while (state.scrollBy(delta) != 0f) {
            extend(position)
            delay(16L)
        }
    }

    fun finish() {
        last = null
        y = null
    }

    return pointerInput(state, selection, firstTrackIndex) {
        try {
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    val index = indexAt(point.y) ?: return@detectDragGesturesAfterLongPress
                    val track = current[index]
                    if (!track.canSelectForDownload()) return@detectDragGesturesAfterLongPress
                    target = !selection.contains(track)
                    selection.toggle(track)
                    last = index
                    y = point.y
                },
                onDrag = { change, _ ->
                    if (last != null) {
                        change.consume()
                        y = change.position.y
                        extend(change.position.y)
                    }
                },
                onDragEnd = ::finish,
                onDragCancel = ::finish,
            )
        } finally {
            finish()
        }
    }
}

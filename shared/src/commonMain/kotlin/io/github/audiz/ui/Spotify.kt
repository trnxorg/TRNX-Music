package io.github.audiz.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ManageSearch
import org.trnx.music.handheld.HandheldTrackActions
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.search.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SpotifyAccountBlock() {
    val client = SpotifyEntry.client ?: return
    val checking = SpotifyEntry.checking
    val signedIn = SpotifyEntry.signedIn == true
    val title = when {
        checking -> "Проверяем аккаунт и тариф…"
        !signedIn -> "Вход в Spotify"
        else -> SpotifyEntry.plan?.let { "Spotify $it" } ?: "Spotify подключён"
    }
    Text(title, style = MaterialTheme.typography.titleMedium)
    if (!signedIn && !checking) {
        Spacer(Modifier.height(8.dp))
        Text("Войдите в Spotify, чтобы слушать музыку в TRNX.", style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (signedIn) {
            Button(enabled = !checking, onClick = client::checkAccount) { Text("Проверить тариф") }
            OutlinedButton(enabled = !checking, onClick = client::logout) { Text("Выйти") }
        } else if (!checking) {
            Button(onClick = client::login) { Text("Войти в Spotify") }
            if (SpotifyEntry.signedIn == null || SpotifyEntry.accountError != null) {
                OutlinedButton(onClick = client::checkAccount) { Text("Проверить вход") }
            }
        }
    }
    SpotifyEntry.accountError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun SpotifyResults(query: String, clear: () -> Unit) {
    val client = SpotifyEntry.client ?: return
    val scope = rememberCoroutineScope()
    val rootList = rememberLazyListState()
    var collection by remember { mutableStateOf<SpotifyRow?>(null) }
    var expanded by remember { mutableStateOf<SearchFilter?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var root by remember { mutableStateOf<SpotifyPage?>(null) }
    val pager = remember(query, client, root) { root?.let(::SpotifyTrackPager) }
    var restoreFocus by remember { mutableStateOf<String?>(null) }
    val inputMode = LocalInputModeManager.current
    val panelVisible = org.trnx.music.handheld.LocalLibraryVisible.current
    val compact = org.trnx.music.handheld.LocalCompactSearch.current
    val parent = collection
    var rows by remember(parent, attempt) { mutableStateOf(if (parent == null) root?.rows else null) }
    var error by remember(parent, attempt) { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf<String?>(null) }
    val message = SpotifyEntry.message
    val back = {
        if (parent == null) clear()
        else {
            restoreFocus = parent.uri
            collection = null
        }
    }
    BackHandler(enabled = panelVisible && parent != null, onBack = back)
    LaunchedEffect(client, query, parent, attempt) {
        SpotifyEntry.message = null
        if (rows == null) {
            try {
                val result = client.find(query, parent)
                rows = result.rows
                if (parent != null) restoreFocus = result.rows.firstOrNull()?.uri
                if (parent == null) {
                    root = result
                    if (result.rows.none { it.kind == "track" })
                        expanded = SearchFilter.entries.firstOrNull { filter -> result.rows.any { it.kind == filter.key } }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "Не удалось загрузить результаты Spotify." }
        }
    }

    val paging = pager?.takeIf { parent == null && panelVisible }
    LaunchedEffect(paging, paging?.requested, selecting) {
        if (paging != null && selecting == null) paging.load { offset -> client.find(query, null, offset) }
    }

    Column(Modifier.fillMaxSize()) {
        if (parent != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text("Назад") }
                Text(parent.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (error != null || message != null) {
            Text(error ?: message.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (error != null) TextButton(onClick = { attempt++ }) { Text("Повторить") }
        }
        val current = rows
        when {
            current == null && error == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            current == null -> Unit
            current.isEmpty() -> Text("Ничего не найдено", Modifier.padding(vertical = 14.dp))
            else -> {
                val groups = remember(current) {
                    listOf(SearchFilter.ARTIST, SearchFilter.ALBUM, SearchFilter.PLAYLIST)
                        .associateWith { f -> current.filter { it.kind == f.key } }.filterValues { it.isNotEmpty() }
                }
                val tracks = if (parent == null) pager?.tracks else null
                val visible = remember(current, expanded, tracks) {
                    groups[expanded].orEmpty() + (tracks ?: current.filter { it.kind == "track" })
                }
                val state = if (parent == null) rootList else rememberLazyListState()
                LaunchedEffect(state, paging, expanded) {
                    if (paging != null && expanded == null) {
                        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.key }
                            .collect { paging.fillViewport(it) }
                    }
                }
                val scroll = remember(state, paging, inputMode) {
                    object : NestedScrollConnection {
                        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                            // Includes a swipe on a short list which already fits the viewport.
                            if (consumed.y + available.y < 0 && inputMode.inputMode == InputMode.Touch)
                                paging?.approach(state.layoutInfo.visibleItemsInfo.lastOrNull()?.key)
                            return Offset.Zero
                        }
                    }
                }
                LazyColumn(Modifier.fillMaxSize().nestedScroll(scroll), state = state, contentPadding = PaddingValues(bottom = 48.dp)) {
                    if (groups.isNotEmpty()) item {
                        Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            groups.forEach { (group, entries) ->
                                MusicGroupButton(group, entries.size, expanded == group, compact = true,
                                    labelsOnly = groups.size > 2, modifier = Modifier.weight(if (group == SearchFilter.PLAYLIST) 1.15f else 1f)) {
                                    expanded = if (group == expanded) null else group
                                }
                            }
                        }
                    }
                    items(visible, key = { it.uri }) { row ->
                        val interactions = remember { MutableInteractionSource() }
                        val focused by interactions.collectIsFocusedAsState()
                        val focus = remember { FocusRequester() }
                        LaunchedEffect(restoreFocus) {
                            if (restoreFocus == row.uri) {
                                if (panelVisible && inputMode.inputMode == InputMode.Keyboard) focus.requestFocus()
                                restoreFocus = null
                            }
                        }
                        val active = SpotifyEntry.player?.trackId == row.uri
                        val song = remember(row) { row.versionTrack() }
                        val versions = LocalShowVersions.current
                        if (song != null) {
                            val held = remember(row.uri) { mutableStateOf(false) }
                            HandheldTrackActions(focused, held)
                            LaunchedEffect(held.value) {
                                if (held.value) {
                                    held.value = false
                                    versions(song)
                                }
                            }
                        }
                        val colors = MaterialTheme.colorScheme
                        Surface(
                            modifier = Modifier.focusRequester(focus).onFocusChanged {
                                if (it.isFocused) paging?.approach(row.uri)
                            },
                            onClick = {
                                if (row.kind != "track") {
                                    collection = row
                                } else if (selecting == null) scope.launch {
                                    selecting = row.uri
                                    SpotifyEntry.message = null
                                    try { client.select(query, parent, row) }
                                    catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { SpotifyEntry.message = e.message ?: "Не удалось включить трек." }
                                    finally { selecting = null }
                                }
                            },
                            interactionSource = interactions,
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) colors.primaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                            border = if (focused) BorderStroke(2.dp, colors.primary) else null,
                        ) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (compact) 4.dp else 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val bitmap = rememberCoverBitmap(row.image, 128)
                                val thumb = Modifier.size(if (compact) 40.dp else 42.dp)
                                    .clip(if (row.kind == "artist") CircleShape else RoundedCornerShape(6.dp))
                                if (bitmap == null) Icon(SpotifyIcon, null, thumb.padding(7.dp), tint = colors.onSurfaceVariant)
                                else Image(bitmap, null, thumb)
                                Column(Modifier.weight(1f)) {
                                    Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyLarge)
                                    if (row.subtitle.isNotBlank()) Text(row.subtitle, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant)
                                }
                                if (selecting == row.uri) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                else if (song != null) {
                                    IconButton(onClick = { versions(song) }, modifier = Modifier.size(36.dp)) {
                                        Icon(Icons.Filled.ManageSearch, "Другие версии", Modifier.size(21.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (paging?.requested == true) item(key = "loading") {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    }
                    if (paging?.failed == true) item(key = "retry") {
                        TextButton(onClick = {
                            restoreFocus = paging.tracks.lastOrNull()?.uri
                            paging.retry()
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text("Не удалось загрузить треки. Повторить")
                        }
                    }
                }
            }
        }
    }
}

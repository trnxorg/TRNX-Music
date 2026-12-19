package io.github.audiz.ui

import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import io.github.audiz.getPlatform
import io.github.audiz.search.SearchSource
import io.github.audiz.search.SearchTarget
import io.github.audiz.search.SearchSuggestion
import io.github.audiz.search.SearchSuggestionType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@Composable
internal fun SearchInputField(
    target: SearchTarget,
    onSourceChange: (SearchSource) -> Unit,
    onTorrentClick: () -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearchClick: () -> Unit,
    isLoading: Boolean,
    onClear: (() -> Unit)? = null,
    onSettingsClick: (() -> Unit)? = null,
    frostedBackdrop: Boolean = false,
    modifier: Modifier = Modifier,
    loadSuggestions: (String) -> Flow<List<SearchSuggestion>> = { emptyFlow() },
    onSuggestionClick: (SearchSuggestion) -> Unit = {}
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val sourceFocus = remember { FocusRequester() }
    val handheld = org.trnx.music.handheld.LocalHandheldControls.current != null
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    val visible = org.trnx.music.handheld.LocalLibraryVisible.current
    var editing by rememberSearchEditing(interactionSource, visible)
    val editingFocused = editing && isFocused
    // Закрытие экранной клавиатуры не снимает фокус с поля.
    val navigateHorizontally = !editing || query.isEmpty() ||
        (handheld && WindowInsets.ime.getBottom(LocalDensity.current) == 0)
    org.trnx.music.handheld.HandheldLibraryEntry(sourceFocus)
    val source = target.source
    val isLink = remember(target, query) { target.trackLink(query) != null }
    val isMobile = remember { getPlatform().isMobile }
    var suggestions by remember(source, query, isFocused, isLink) {
        mutableStateOf<List<SearchSuggestion>>(emptyList())
    }
    var suggestionsDismissed by remember(source, query, isFocused) { mutableStateOf(false) }
    var selectedSuggestion by remember(query, suggestions) { mutableStateOf(-1) }
    var anchorHeight by remember { mutableIntStateOf(0) }
    var anchorBottom by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val showSuggestions = editingFocused && !isLink && !suggestionsDismissed && suggestions.isNotEmpty()
    val space = if (showSuggestions && anchorHeight > 0) {
        val inset = maxOf(WindowInsets.ime.getBottom(density), WindowInsets.safeDrawing.getBottom(density))
        val windowBottom = visibleSearchBottom(LocalWindowInfo.current.containerSize.height - inset)
        with(density) { (windowBottom - anchorBottom).toDp() }
    } else 0.dp
    val suggestionsExpanded = space >= 52.dp

    LaunchedEffect(editingFocused) {
        if (editingFocused && isMobile && (handheld || inputMode.inputMode == androidx.compose.ui.input.InputMode.Touch)) {
            keyboardController?.show()
        }
    }

    LaunchedEffect(source, query, editingFocused, isLink, suggestionsDismissed) {
        suggestions = emptyList()
        if (editingFocused && query.isNotBlank() && !isLink && !suggestionsDismissed) {
            loadSuggestions(query).collect { rows ->
                // Enter and the search button already submit the text in the field.
                suggestions = rows.filterNot { it.type == SearchSuggestionType.QUERY }
            }
        }
    }

    val selectSuggestion: (SearchSuggestion) -> Unit = { suggestion ->
        suggestionsDismissed = true
        keyboardController?.hide()
        focusManager.clearFocus()
        onSuggestionClick(suggestion)
    }

    val handleSearch = {
        suggestionsDismissed = true
        keyboardController?.hide()
        focusManager.clearFocus()
        if (query.isNotBlank() && !isLoading) {
            onSearchClick()
        }
    }

    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    val frostedFill = if (frostedBackdrop) {
        if (isDarkTheme) colors.surfaceContainerLow.copy(alpha = 0.52f)
        else colors.surface.copy(alpha = 0.84f)
    } else {
        androidx.compose.ui.graphics.Color.Transparent
    }
    val idleBorderColor = if (frostedBackdrop) {
        colors.onSurface.copy(alpha = if (isDarkTheme) 0.22f else 0.14f)
    } else {
        colors.outlineVariant
    }

    val inputField: @Composable RowScope.(Boolean, Boolean) -> Unit = { narrow, compact ->
        Row(
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(frostedFill)
                .border(
                    width = if (isFocused || isLink) 1.5.dp else 1.dp,
                    color = if (isLink) colors.primary else if (isFocused) colors.primary else idleBorderColor,
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(horizontal = if (narrow) 6.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!narrow || isLink) {
                Icon(
                    imageVector = if (isLink) Icons.Filled.Link else Icons.Filled.Search,
                    contentDescription = if (isLink) "Ссылка на трек" else "Поиск",
                    tint = if (isLink || isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(18.dp)
                )

                Spacer(modifier = Modifier.width(8.dp))
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = when {
                                narrow -> "Поиск"
                                source == SearchSource.YOUTUBE_VIDEO -> "Поиск видео"
                                source == SearchSource.YOUTUBE_MUSIC -> "YouTube Music"
                                source == SearchSource.SOUNDCLOUD -> "SoundCloud"
                                source == SearchSource.SPOTIFY -> "Spotify"
                                source == SearchSource.LOCAL -> "На устройстве"
                                else -> "Поиск музыки"
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant.copy(alpha = if (frostedBackdrop) 0.85f else 0.7f)
                    )
                }

                BasicTextField(
                    enabled = visible,
                    readOnly = !editing,
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .searchNavigation(
                            fallback = sourceFocus,
                            navigateHorizontally = navigateHorizontally,
                            onVertical = { down ->
                                val next = nextSuggestion(selectedSuggestion, if (suggestionsExpanded) suggestions.size else 0, down)
                                if (next != null) selectedSuggestion = next
                                next != null
                            },
                            onConfirm = {
                                val item = suggestions.getOrNull(selectedSuggestion)
                                when {
                                    suggestionsExpanded && item != null -> { selectSuggestion(item); true }
                                    !editing -> { editing = true; true }
                                    else -> false
                                }
                            },
                            onEscape = {
                                if (suggestionsExpanded) suggestionsDismissed = true
                                suggestionsExpanded
                            },
                        )
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                                val item = suggestions.getOrNull(selectedSuggestion)
                                if (suggestionsExpanded && item != null) selectSuggestion(item)
                                else if (!editing) editing = true
                                else if (query.isBlank()) keyboardController?.show() else handleSearch()
                                true
                            } else false
                        },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    interactionSource = interactionSource,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (suggestionsExpanded && selectedSuggestion >= 0) {
                                suggestions.getOrNull(selectedSuggestion)?.let(selectSuggestion)
                            } else handleSearch()
                        }
                    )
                )
            }

            // С крестовины переходим сразу между полем и источником.
            val inlineAction = Modifier.size(24.dp).focusProperties { canFocus = !handheld }
            if (query.isEmpty()) {
                Box(
                    modifier = inlineAction
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                clipboardManager.getText()?.text?.let { text ->
                                    if (text.isNotBlank()) {
                                        onQueryChange(text)
                                    }
                                }
                            }
                        )
                        .pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentPaste,
                        contentDescription = "Вставить из буфера",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else if (onClear != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = inlineAction
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                onClear()
                                if (compact) focusManager.clearFocus()
                            }
                        )
                        .pointerHoverIcon(PointerIcon.Hand),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Очистить поиск",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    val searchButton: @Composable (Modifier) -> Unit = { buttonModifier ->
        run {
            Button(
                onClick = handleSearch,
                enabled = query.isNotBlank() && !isLoading,
                modifier = buttonModifier
                    .height(42.dp)
                    .pointerHoverIcon(PointerIcon.Hand),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = if (isLink) Icons.Filled.PlayArrow else Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = when {
                            isLoading -> "Загрузка..."
                            isLink -> "Включить"
                            else -> "Найти"
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }

    }

    val trailingButton: @Composable () -> Unit = {
        if (editingFocused) {
            IconButton(
                onClick = {
                    keyboardController?.hide()
                    focusManager.clearFocus()
                },
                modifier = Modifier
                    .size(42.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = CircleShape
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Скрыть клавиатуру",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else if (onSettingsClick != null) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(frostedFill)
                    .border(1.dp, idleBorderColor, RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                        onSettingsClick()
                    }
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "Настройки",
                    tint = if (frostedBackdrop) colors.onSurface.copy(alpha = 0.9f) else colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val isCompact = maxWidth < 520.dp
        val narrow = maxWidth < 300.dp
        val compactSource = handheld && maxWidth < 220.dp
        val showSourceLabel = maxWidth >= 640.dp
        // Одна и та же иерархия при любом состоянии, иначе поле теряет фокус при вводе первого символа
        Row(
            modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                anchorHeight = it.size.height
                anchorBottom = it.positionInWindow().y.toInt() + it.size.height
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 8.dp)
        ) {
            inputField(narrow, isCompact)
            SearchEngineSelector(
                modifier = Modifier.focusRequester(sourceFocus),
                compact = compactSource,
                source = source,
                showLabel = showSourceLabel,
                onSourceChange = onSourceChange,
                onTorrentClick = onTorrentClick,
            )
            if (!isCompact) {
                if (!isMobile || !editingFocused || query.isNotBlank()) searchButton(Modifier)
                trailingButton()
            } else if (query.isNotBlank()) {
                FilledIconButton(
                    onClick = handleSearch,
                    enabled = !isLoading,
                    modifier = Modifier
                        .size(42.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Icon(
                        imageVector = if (isLink) Icons.Filled.PlayArrow else Icons.Filled.Search,
                        contentDescription = if (isLink) "Включить" else "Найти",
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                trailingButton()
            }
        }
        SearchSuggestionsMenu(
            expanded = suggestionsExpanded,
            suggestions = suggestions,
            query = query,
            selectedIndex = selectedSuggestion,
            width = maxWidth,
            anchorHeight = anchorHeight,
            available = space,
            onDismiss = { suggestionsDismissed = true },
            onSelect = selectSuggestion
        )
    }
}

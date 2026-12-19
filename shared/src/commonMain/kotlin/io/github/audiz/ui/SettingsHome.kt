package io.github.audiz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalPointerSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.settings.HANDHELD_MODE
import androidx.compose.ui.zIndex

@Composable
private fun HomeSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .pointerHoverIcon(PointerIcon.Hand),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun HomePinCheckboxRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clickable(enabled = enabled, role = Role.Checkbox) { onCheckedChange(!checked) }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun HomeBackgroundsSettings(state: SettingsState, actions: SettingsActions) {
    HomeSwitchRow(
        title = "Обложка под поиском",
        description = if (state.uiMode == HANDHELD_MODE) {
            "Фон правой панели в режиме Handheld"
        } else {
            "Обложка текущего трека на фоне главной"
        },
        checked = state.isHomeHeroBackdropEnabled,
        onCheckedChange = actions.onToggleHomeHeroBackdrop,
    )
    if (state.isHomeHeroBackdropEnabled) {
        HomePinCheckboxRow(
            title = "Закрепить обложку",
            description = when {
                state.isHomeHeroCoverPinned -> "Фон не меняется при смене трека"
                state.canPinHomeHeroCover -> "Оставить текущую обложку при смене трека"
                else -> "Сначала включите трек с обложкой"
            },
            checked = state.isHomeHeroCoverPinned,
            enabled = state.canPinHomeHeroCover,
            onCheckedChange = actions.onToggleHomeHeroCoverPinned,
        )
    }
    Spacer(Modifier.height(4.dp))
    HomeSwitchRow(
        title = "Обложки на карточках",
        description = "Фон быстрого доступа и медиатеки",
        checked = state.isHomeRowCoversEnabled,
        onCheckedChange = actions.onToggleHomeRowCovers,
    )
    if (state.isHomeRowCoversEnabled) {
        HomePinCheckboxRow(
            title = "Закрепить обложки карточек",
            description = if (state.isHomeRowCoversPinned) {
                "Фоны карточек закреплены"
            } else {
                "Сохранить обложки из «Любимых» и истории"
            },
            checked = state.isHomeRowCoversPinned,
            enabled = true,
            onCheckedChange = actions.onToggleHomeRowCoversPinned,
        )
    }
}

@Composable
internal fun HomeSectionsSettings(state: SettingsState, actions: SettingsActions) {
    Text("Блоки на главной", style = MaterialTheme.typography.labelLarge)
    Text(
        "Включайте, отключайте и перетаскивайте за название или стрелками",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
    val layout = state.homeLayout
    val latestLayout by rememberUpdatedState(layout)
    val latestOnSave by rememberUpdatedState(actions.onSaveHomeLayout)
    val reorderState = remember { HomeSectionReorderState() }
    // Как только сохранённый порядок пришёл из настроек — локальный порядок перетаскивания больше не нужен.
    LaunchedEffect(layout) { reorderState.onLayoutChanged() }
    val entries = reorderState.displayEntries(layout)
    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val density = LocalDensity.current
    val elevationPx = with(density) { 6.dp.toPx() }
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { containerCoords = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val section = reorderState.findSectionAt(down.position) ?: return@awaitEachGesture
                    val drag = awaitVerticalPointerSlopOrCancellation(down.id, down.type) { change, _ ->
                        change.consume()
                    } ?: return@awaitEachGesture
                    val current = latestLayout
                    if (!reorderState.startDrag(section, down.position.y, current.entries)) return@awaitEachGesture
                    var completed = false
                    try {
                        reorderState.dragTo(drag.position.y)
                        completed = verticalDrag(drag.id) { change ->
                            change.consume()
                            reorderState.dragTo(change.position.y)
                        }
                    } finally {
                        val order = reorderState.finishDrag()
                        val base = latestLayout
                        if (completed && order != null && order != base.entries.map { it.section }) {
                            latestOnSave(base.reordered(order))
                        } else {
                            reorderState.clearOrder()
                        }
                    }
                }
            }
    ) {
        entries.forEachIndexed { index, entry ->
            key(entry.section) {
                val isDragging = reorderState.draggedSection == entry.section
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .onGloballyPositioned { coords ->
                            val outer = containerCoords ?: return@onGloballyPositioned
                            if (outer.isAttached && coords.isAttached) {
                                val rect = outer.localBoundingBoxOf(coords, clipBounds = false)
                                reorderState.updateRowBounds(entry.section, rect.top, rect.height)
                            }
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .graphicsLayer {
                                if (isDragging) {
                                    translationY = reorderState.dragOffsetY
                                    scaleX = 1.015f
                                    scaleY = 1.015f
                                    shadowElevation = elevationPx
                                }
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isDragging) colors.surfaceContainerHigh else Color.Transparent
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Switch(
                            checked = entry.visible,
                            onCheckedChange = { actions.onSaveHomeLayout(layout.withVisible(entry.section, it)) },
                            modifier = Modifier.pointerHoverIcon(PointerIcon.Hand),
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .onGloballyPositioned { coords ->
                                    if (reorderState.draggedSection == null) {
                                        val outer = containerCoords ?: return@onGloballyPositioned
                                        if (outer.isAttached && coords.isAttached) {
                                            val rect = outer.localBoundingBoxOf(coords, clipBounds = false)
                                            reorderState.updateTitleRange(entry.section, rect.left, rect.right)
                                        }
                                    }
                                },
                        ) {
                            Text(
                                entry.section.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isDragging) colors.primary else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                entry.section.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        CompactMoveIconButton(
                            icon = Icons.Filled.ArrowUpward,
                            contentDescription = "Выше",
                            enabled = index > 0,
                            onClick = { actions.onSaveHomeLayout(layout.moved(entry.section, -1)) },
                        )
                        CompactMoveIconButton(
                            icon = Icons.Filled.ArrowDownward,
                            contentDescription = "Ниже",
                            enabled = index < entries.lastIndex,
                            onClick = { actions.onSaveHomeLayout(layout.moved(entry.section, 1)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactMoveIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    Box(
        modifier = Modifier
            .size(width = 30.dp, height = 40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/**
 * Состояние перетаскивания блоков главной.
 *
 * Во время жеста порядок хранится локально ([order]) и пересчитывается детерминированно по смещению
 * указателя относительно снимка высот строк, сделанного в начале жеста. Сохранение выполняется один раз
 * при отпускании — так асинхронное обновление настроек и повторные измерения layout не сбивают позицию.
 */
private class HomeSectionReorderState {
    var draggedSection by mutableStateOf<HomeSection?>(null)
        private set
    var dragOffsetY by mutableFloatStateOf(0f)
        private set

    /** Локальный порядок: во время жеста и до прихода сохранённого layout после отпускания. */
    private var order by mutableStateOf<List<HomeSection>?>(null)

    // Нетрансформированные границы строк и горизонтальный диапазон заголовков в координатах контейнера.
    private val rowTops = HashMap<HomeSection, Float>()
    private val rowHeights = HashMap<HomeSection, Float>()
    private val titleRanges = HashMap<HomeSection, ClosedFloatingPointRange<Float>>()

    // Снимок на момент начала жеста.
    private var heights: Map<HomeSection, Float> = emptyMap()
    private var baseTop = 0f
    private var totalHeight = 0f
    private var startTop = 0f
    private var startPointerY = 0f

    fun displayEntries(layout: HomeLayout): List<HomeSectionEntry> {
        val local = order ?: return layout.entries
        val bySection = layout.entries.associateBy { it.section }
        val result = local.mapNotNull { bySection[it] }
        return if (result.size == layout.entries.size) result else layout.entries
    }

    fun onLayoutChanged() {
        if (draggedSection == null) order = null
    }

    fun clearOrder() {
        order = null
    }

    fun updateRowBounds(section: HomeSection, top: Float, height: Float) {
        rowTops[section] = top
        rowHeights[section] = height
    }

    fun updateTitleRange(section: HomeSection, left: Float, right: Float) {
        titleRanges[section] = left..right
    }

    fun findSectionAt(position: Offset): HomeSection? =
        rowTops.entries.firstOrNull { (section, top) ->
            val height = rowHeights[section] ?: return@firstOrNull false
            val range = titleRanges[section] ?: return@firstOrNull false
            position.y >= top && position.y < top + height && position.x in range
        }?.key

    fun startDrag(section: HomeSection, pointerY: Float, entries: List<HomeSectionEntry>): Boolean {
        val sections = entries.map { it.section }
        if (section !in sections) return false
        val snapshot = HashMap<HomeSection, Float>(sections.size)
        for (s in sections) snapshot[s] = rowHeights[s] ?: return false
        heights = snapshot
        baseTop = sections.minOf { rowTops[it] ?: return false }
        totalHeight = snapshot.values.sum()
        startTop = slotTop(sections, section)
        startPointerY = pointerY
        order = sections
        draggedSection = section
        dragOffsetY = 0f
        return true
    }

    fun dragTo(pointerY: Float) {
        val current = draggedSection ?: return
        val currentOrder = order ?: return
        val height = heights[current] ?: return
        val maxTop = (baseTop + totalHeight - height).coerceAtLeast(baseTop)
        val desiredTop = (startTop + pointerY - startPointerY).coerceIn(baseTop, maxTop)

        // Позиция вставки, при которой слот перетаскиваемого блока ближе всего к желаемой позиции.
        val others = currentOrder.filter { it != current }
        var acc = baseTop
        var insertAt = 0
        for (other in others) {
            val otherHeight = heights[other] ?: 0f
            if (desiredTop > acc + otherHeight / 2f) {
                insertAt++
                acc += otherHeight
            } else {
                break
            }
        }
        val newOrder = others.toMutableList().apply { add(insertAt, current) }
        if (newOrder != currentOrder) order = newOrder
        dragOffsetY = desiredTop - slotTop(newOrder, current)
    }

    /** Завершает жест и возвращает итоговый порядок (или null, если жеста не было). */
    fun finishDrag(): List<HomeSection>? {
        val wasDragging = draggedSection != null
        draggedSection = null
        dragOffsetY = 0f
        return if (wasDragging) order else null
    }

    private fun slotTop(sections: List<HomeSection>, section: HomeSection): Float {
        var top = baseTop
        for (s in sections) {
            if (s == section) break
            top += heights[s] ?: 0f
        }
        return top
    }
}

@Composable
internal fun HomeFreshSourceSettings(state: SettingsState, actions: SettingsActions) {
    var picking by remember { mutableStateOf(false) }
    val selected = state.homeFreshSources.firstOrNull { it.key == state.homeFreshSourceKey }
    Text("Свежие треки", style = MaterialTheme.typography.labelLarge)
    Text(
        "Новинки подключённых сервисов или первые три трека выбранного плейлиста",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button) { picking = true }
            .pointerHoverIcon(PointerIcon.Hand),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = selected?.title ?: state.homeFreshSourceKey?.let { "Недоступен" } ?: "Автоматически",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (picking) {
        AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text("Источник свежих треков") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    FreshSourceOption("Автоматически", state.homeFreshSourceKey == null) {
                        actions.onSaveHomeFreshSource(null)
                        picking = false
                    }
                    if (state.homeFreshSources.isEmpty()) {
                        Text(
                            "Список плейлистов ещё загружается или нужна авторизация",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    state.homeFreshSources.groupBy { it.group }.forEach { (group, items) ->
                        Text(
                            group,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                        )
                        items.forEach { source ->
                            FreshSourceOption(source.title, source.key == state.homeFreshSourceKey) {
                                actions.onSaveHomeFreshSource(source.key)
                                picking = false
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = false }) { Text("Закрыть") } },
        )
    }
}

@Composable
private fun FreshSourceOption(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

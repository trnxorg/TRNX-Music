package io.github.audiz.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalPointerSlopOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalPointerSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.PlayerActions
import io.github.audiz.player.PlayerSwipePlan
import io.github.audiz.player.PlayerUiState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun MobileMiniPlayerBar(
    state: PlayerUiState,
    actions: PlayerActions,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progressProvider = rememberSmoothProgress(
        positionMs = state.currentPositionMs,
        durationMs = state.durationMs,
        isPlaying = state.isActivelyPlaying && !state.isPlayLoading,
        trackKey = state.trackId,
    )

    val currentActions by rememberUpdatedState(actions)
    var miniPlayerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val swipeGuard = remember { PlayerSwipeGuard() }
    val expandDragModifier = Modifier.pointerInput(swipeGuard) {
        val openThreshold = 96.dp.toPx()
        var distance = 0f
        var dragging = false

        fun finish(open: Boolean) {
            if (dragging) {
                dragging = false
                currentActions.onMobilePlayerDragEnd(open)
            }
        }

        try {
            detectPlayerDrag(
                guard = swipeGuard,
                orientation = Orientation.Vertical,
                onDragStart = {
                    dragging = true
                    distance = 0f
                },
                onDrag = { delta ->
                    distance = (distance - delta).coerceAtLeast(0f)
                    val top = miniPlayerCoordinates
                        ?.takeIf { it.isAttached && distance > 0f }
                        ?.positionInRoot()?.y?.minus(distance)
                    currentActions.onMobilePlayerDrag(top)
                },
                onDragEnd = { finish(distance >= openThreshold) },
                onDragCancel = { finish(false) }
            )
        } finally {
            finish(false)
        }
    }

    val coverBitmap = rememberCoverBitmap(state.coverUri, 200)

    ElevatedCard(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { miniPlayerCoordinates = it }
            .then(expandDragModifier)
            .border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 8.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(4.dp)
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().appWallpaper(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onExpand
                    )
                    .pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 5.dp, bottom = 2.dp)
                        .size(width = 36.dp, height = 3.5.dp)
                        .background(
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                            CircleShape
                        )
                )
            }

            MiniPlayerProgressBar(
                progressProvider = progressProvider,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp)
                    .padding(top = 1.dp)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 10.dp)
                    .padding(bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onExpand
                        )
                        .pointerHoverIcon(PointerIcon.Hand),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.75f)
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverBitmap != null) {
                            Image(
                                bitmap = coverBitmap,
                                contentDescription = "Обложка трека",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            if (state.isActivelyPlaying && state.isSpectrumVisualizerEnabled) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.28f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    NowPlayingIndicator(
                                        isPlaying = true,
                                        color = Color.White,
                                        maxHeight = 14.dp
                                    )
                                }
                            }
                        } else if (state.isActivelyPlaying && state.isSpectrumVisualizerEnabled) {
                            NowPlayingIndicator(
                                isPlaying = true,
                                color = MaterialTheme.colorScheme.onPrimary,
                                maxHeight = 18.dp
                            )
                        } else if (state.isPaused) {
                            Icon(
                                imageVector = Icons.Filled.Pause,
                                contentDescription = "Пауза",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.MusicNote,
                                contentDescription = "Музыка",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BouncingMarqueeText(
                                text = state.fullTrackTitle,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f),
                                enableCopy = false
                            )
                            AiTrackBadge(state.trackId, state.trackArtists)
                        }
                        if (state.isWave) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                WaveSourcePill(
                                    source = state.waveSource,
                                    emphasized = true,
                                    compact = true,
                                    isFallback = state.isWaveFallback,
                                )
                                Text(
                                    text = state.contextLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (state.isThematicWave && actions.onResetWave != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = { actions.onResetWave.invoke() }
                                            )
                                            .pointerHoverIcon(PointerIcon.Hand),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Сбросить к обычной волне",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                PlayerTransportControls(
                    state, actions, skipSize = 42.dp, playSize = 48.dp, spacing = 4.dp,
                    controlModifier = swipeGuard.controlModifier,
                )
            }
        }
    }
}

internal fun Modifier.clipAboveMiniPlayer(top: Float): Modifier = clip(GenericShape { size, _ ->
    addRect(Rect(0f, 0f, size.width, top.coerceIn(0f, size.height)))
})

/**
 * ⏱ Неинтерактивная шкала прогресса для мини-плеера (только индикация).
 * Не перехватывает клики и жесты, позволяя свободно нажимать и свайпать мини-плеер вверх.
 */
@Composable
private fun MiniPlayerProgressBar(
    progressProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.90f)
    Canvas(modifier = modifier.fillMaxWidth().height(3.dp)) {
        val cornerRadius = CornerRadius(size.height / 2f)
        drawRoundRect(
            color = trackColor,
            size = size,
            cornerRadius = cornerRadius,
        )
        val activeWidth = size.width * progressProvider().coerceIn(0f, 1f)
        if (activeWidth > 0f) {
            drawRoundRect(
                color = activeColor,
                size = Size(activeWidth, size.height),
                cornerRadius = cornerRadius,
            )
        }
    }
}

private class PlayerSwipeGuard {
    val controlPointers = mutableSetOf<PointerId>()

    val controlModifier: Modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            // Controls receive the Main pass before the enclosing player.
            val down = awaitFirstDown(requireUnconsumed = false)
            controlPointers.add(down.id)
            try {
                // Use touch tolerance for mouse clicks too. Only a deliberate drag cancels a tap.
                awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
            } finally {
                controlPointers.remove(down.id)
            }
        }
    }
}

private suspend fun PointerInputScope.detectPlayerDrag(
    guard: PlayerSwipeGuard,
    orientation: Orientation,
    onDragStart: () -> Unit = {},
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onDrag: (Float) -> Unit,
) {
    val horizontal = orientation == Orientation.Horizontal
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (down.id in guard.controlPointers) return@awaitEachGesture

        var overSlop = 0f
        val acceptDrag: (PointerInputChange, Float) -> Unit = { change, distance ->
            change.consume()
            overSlop = distance
        }
        val firstDrag = if (horizontal) {
            awaitHorizontalPointerSlopOrCancellation(down.id, down.type, acceptDrag)
        } else {
            awaitVerticalPointerSlopOrCancellation(down.id, down.type, acceptDrag)
        } ?: return@awaitEachGesture

        onDragStart()
        onDrag(overSlop)
        val move: (PointerInputChange) -> Unit = { change ->
            val delta = change.positionChange()
            onDrag(if (horizontal) delta.x else delta.y)
            change.consume()
        }
        val completed = if (horizontal) horizontalDrag(firstDrag.id, move) else verticalDrag(firstDrag.id, move)
        if (completed) onDragEnd() else onDragCancel()
    }
}

@Composable
internal fun MobileFullPlayerSheet(
    state: PlayerUiState,
    actions: PlayerActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backHandlerEnabled: Boolean = true,
    nextSwipe: PlayerSwipePlan? = null,
    previousSwipe: PlayerSwipePlan? = null,
    planSwipe: (previous: Boolean) -> PlayerSwipePlan? = { previous -> if (previous) previousSwipe else nextSwipe },
    onCommitSwipe: (PlayerSwipePlan) -> Boolean = { false },
    findSwipeCoverFile: suspend (FullTrackInfo) -> String? = { null },
) {
    BackHandler(enabled = backHandlerEnabled, onBack = onDismiss)

    val coroutineScope = rememberCoroutineScope()
    var dragOffsetY by remember { mutableStateOf(0f) }
    val animatedOffsetY = remember { Animatable(0f) }

    val currentActions by rememberUpdatedState(actions)
    val currentState by rememberUpdatedState(state)
    val swipeGuard = remember { PlayerSwipeGuard() }
    val controlModifier = swipeGuard.controlModifier
    val trackSwipeFraction = remember { mutableFloatStateOf(0f) }
    val currentPlanSwipe by rememberUpdatedState(planSwipe)
    val commitSwipe by rememberUpdatedState(onCommitSwipe)
    var swipePlan by remember { mutableStateOf<PlayerSwipePlan?>(null) }
    var outgoingState by remember { mutableStateOf<PlayerUiState?>(null) }
    var swipeInProgress by remember { mutableStateOf(false) }
    var slideFinished by remember { mutableStateOf(false) }
    var slideJob by remember { mutableStateOf<Job?>(null) }
    val nextCover = rememberTrackSwipeCover(nextSwipe?.track, findSwipeCoverFile)
    val previousCover = rememberTrackSwipeCover(swipePlan?.takeIf { it.previous }?.track, findSwipeCoverFile)
    val currentNextCover by rememberUpdatedState(nextCover)
    val currentPreviousCover by rememberUpdatedState(previousCover)
    // Hold the selected bitmap through the exit animation even if playback has already planned another track.
    var confirmedCover by remember { mutableStateOf<ImageBitmap?>(null) }

    fun clearSwipeOverlay() {
        trackSwipeFraction.floatValue = 0f
        swipePlan = null
        outgoingState = null
        confirmedCover = null
        slideFinished = false
    }

    fun animateSwipe(destination: Float, onFinished: () -> Unit) {
        slideJob?.cancel()
        slideJob = coroutineScope.launch {
            animate(trackSwipeFraction.floatValue, destination, animationSpec = tween(180, easing = FastOutSlowInEasing)) { value, _ ->
                trackSwipeFraction.floatValue = value
            }
            onFinished()
        }
    }

    fun cancelSwipe() {
        swipeInProgress = false
        animateSwipe(0f) { swipePlan = null }
    }

    LaunchedEffect(nextSwipe, previousSwipe, state.trackId) {
        val plan = swipePlan ?: return@LaunchedEffect
        if (!swipeInProgress) return@LaunchedEffect
        val livePlan = if (plan.previous) previousSwipe else nextSwipe
        if (state.trackId != plan.currentId || livePlan == null) {
            cancelSwipe()
        } else if (livePlan != plan) {
            swipePlan = livePlan
        }
    }

    LaunchedEffect(slideFinished, state.trackId, state.isNextLoading, state.isPrevLoading, state.isPlayLoading) {
        if (slideFinished) {
            val targetTrackChanged = swipePlan?.currentId != state.trackId
            val loadingDone = !state.isNextLoading && !state.isPrevLoading && !state.isPlayLoading
            if (targetTrackChanged || loadingDone) {
                clearSwipeOverlay()
            }
        }
    }

    val trackSwipeModifier = Modifier.pointerInput(swipeGuard) {
        val swipeThreshold = 64.dp.toPx()
        var distance = 0f
        detectPlayerDrag(
            guard = swipeGuard,
            orientation = Orientation.Horizontal,
            onDragStart = {
                if (!slideFinished) {
                    val pendingPlan = swipePlan
                    if (outgoingState != null && pendingPlan != null) {
                        // Предыдущий слайд ещё доезжает — фиксируем его сразу, чтобы быстрый свайп не терялся.
                        slideJob?.cancel()
                        commitSwipe(pendingPlan)
                        clearSwipeOverlay()
                        distance = 0f
                    } else {
                        slideJob?.cancel()
                        distance = trackSwipeFraction.floatValue * size.width
                    }
                    swipeInProgress = true
                }
            },
            onDrag = { amount ->
                if (swipeInProgress) {
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    distance = (distance + amount).coerceIn(-width, width)
                    val desired = currentPlanSwipe(distance > 0f)
                    swipePlan = desired
                    val fraction = distance / width
                    trackSwipeFraction.floatValue = if (desired == null) fraction * 0.12f else fraction
                }
            },
            onDragEnd = {
                if (swipeInProgress) {
                    val plan = swipePlan
                    swipeInProgress = false
                    if (plan != null && kotlin.math.abs(distance) >= swipeThreshold) {
                        // Сначала плавно доезжаем слайдом, и только потом запускаем тяжёлую
                        // подготовку трека, чтобы она не съедала кадры анимации.
                        outgoingState = currentState
                        confirmedCover = if (plan.previous) currentPreviousCover.value else currentNextCover.value
                        val destination = if (plan.previous) 1f else -1f
                        animateSwipe(destination) {
                            val committed = commitSwipe(plan)
                            when {
                                committed && plan.track == null -> slideFinished = true
                                committed || currentState.trackId != plan.currentId -> clearSwipeOverlay()
                                else -> {
                                    outgoingState = null
                                    confirmedCover = null
                                    animateSwipe(0f) { swipePlan = null }
                                }
                            }
                        }
                    } else {
                        cancelSwipe()
                    }
                }
            },
            onDragCancel = { if (swipeInProgress) cancelSwipe() },
        )
    }

    val dismissDragModifier = Modifier.pointerInput(swipeGuard) {
        detectPlayerDrag(
            guard = swipeGuard,
            orientation = Orientation.Vertical,
            onDrag = { dragAmount ->
                if (dragAmount > 0 || dragOffsetY > 0) {
                    dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
                }
            },
            onDragEnd = {
                if (dragOffsetY > 120f) {
                    onDismiss()
                } else {
                    coroutineScope.launch {
                        animatedOffsetY.snapTo(dragOffsetY)
                        dragOffsetY = 0f
                        animatedOffsetY.animateTo(0f, tween(150, easing = FastOutSlowInEasing))
                    }
                }
            },
            onDragCancel = {
                dragOffsetY = 0f
            }
        )
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .then(trackSwipeModifier)
            .then(dismissDragModifier)
            .offset { IntOffset(0, (dragOffsetY + animatedOffsetY.value).roundToInt()) },
        color = MaterialTheme.colorScheme.surface
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().clipToBounds().appWallpaper(),
        ) {
            val widthPx = constraints.maxWidth.toFloat()
            val pageWidth = maxWidth
            val visiblePlan = swipePlan
            if (visiblePlan != null) {
                val cover = when {
                    outgoingState != null -> confirmedCover
                    visiblePlan.previous -> previousCover.value
                    visiblePlan == nextSwipe -> nextCover.value
                    else -> null
                }
                val track = visiblePlan.track
                val previewState = state.forSwipePreview(track)
                val previewActions = remember(
                    actions.onConfigClick != null,
                    actions.onResetWave != null,
                    track != null,
                ) {
                    PlayerActions(
                        onConfigClick = previewAction(actions.onConfigClick != null),
                        onResetWave = previewAction(actions.onResetWave != null),
                        onToggleFavorite = previewAction(track != null),
                        onManageTrackRemoval = inertPreviewAction,
                        onSaveOrManageTrack = inertPreviewAction,
                        onAddToPlaylist = inertPreviewAction,
                    )
                }
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            translationX = (trackSwipeFraction.floatValue + if (visiblePlan.previous) -1f else 1f) * widthPx
                        }
                        .clearAndSetSemantics { hideFromAccessibility() }
                        .focusProperties { canFocus = false },
                ) {
                    MobileFullPlayerPage(
                        state = previewState,
                        actions = previewActions,
                        onDismiss = {},
                        maxWidth = pageWidth,
                        swipePreviewCover = { modifier ->
                            TrackSwipeCover(cover, isWaitingForTrack = track == null, modifier = modifier)
                        },
                    )
                }
            }
            MobileFullPlayerPage(
                state = outgoingState ?: state,
                actions = actions,
                onDismiss = onDismiss,
                maxWidth = pageWidth,
                modifier = Modifier.graphicsLayer { translationX = trackSwipeFraction.floatValue * widthPx },
                controlModifier = controlModifier,
            )
        }
    }
}

private val inertPreviewAction: () -> Unit = {}
private fun previewAction(visible: Boolean): (() -> Unit)? = inertPreviewAction.takeIf { visible }

private fun PlayerUiState.forSwipePreview(track: FullTrackInfo?): PlayerUiState {
    val localTrack = track?.id?.startsWith("local:") == true
    return copy(
        trackTitle = track?.title ?: "Загружаем следующий трек",
        artistName = track?.artists?.joinToString { it.name }.orEmpty(),
        trackArtists = track?.artists.orEmpty(),
        trackId = track?.id,
        coverUri = track?.coverUri,
        durationMs = track?.durationMs ?: 0L,
        currentPositionMs = 0L,
        bitrate = null,
        isNextLoading = false,
        isPrevLoading = false,
        isPlayLoading = false,
        isSavingToDisk = false,
        isSharing = false,
        isFavorite = false,
        isDisliked = false,
        playlistCount = 0,
        isSavedToDisk = localTrack,
        isLocalTrack = localTrack,
        hasTrackCandidate = track != null,
        canSaveTrack = track != null && !localTrack,
    )
}

@Composable
private fun MobileFullPlayerPage(
    state: PlayerUiState,
    actions: PlayerActions,
    onDismiss: () -> Unit,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    controlModifier: Modifier = Modifier,
    swipePreviewCover: (@Composable (Modifier) -> Unit)? = null,
) {
    val isNarrow = maxWidth < 360.dp
    val horizontalPadding = when {
        maxWidth < 300.dp -> 10.dp
        isNarrow -> 16.dp
        else -> 24.dp
    }
    val isPreview = swipePreviewCover != null

    Column(
        modifier = Modifier.fillMaxSize().then(modifier)
            .statusBarsPadding().navigationBarsPadding()
            .padding(horizontal = horizontalPadding)
            .padding(top = 8.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 4.dp, bottom = 12.dp)
                    .size(width = 40.dp, height = 4.5.dp)
                    .background(
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                        CircleShape
                    )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(44.dp).then(controlModifier)
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "Свернуть плеер",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    // Надпись волны не должна перехватывать клики и свайп вниз под верхней ручкой; кликабелен только значок слева.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        if (state.isWave) {
                            val badgeModifier = if (actions.onOpenWaveThemes != null) {
                                Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .then(controlModifier)
                                    .clickable(
                                        role = Role.Button,
                                        onClick = { actions.onOpenWaveThemes.invoke() }
                                    )
                                    .pointerHoverIcon(PointerIcon.Hand)
                            } else {
                                Modifier
                            }
                            WaveSourcePill(
                                source = state.waveSource,
                                modifier = badgeModifier,
                                emphasized = true,
                                compact = true,
                                isFallback = state.isWaveFallback,
                            )
                        }
                        FullPlayerContextLabel(
                            state = state,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (state.isThematicWave && actions.onResetWave != null) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
                                .then(controlModifier)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { actions.onResetWave.invoke() }
                                )
                                .pointerHoverIcon(PointerIcon.Hand),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Сбросить к обычной волне",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }

                if (actions.onConfigClick != null) {
                    IconButton(
                        onClick = { actions.onConfigClick.invoke() },
                        modifier = Modifier.size(44.dp).then(controlModifier)
                    ) {
                        FullPlayerSettingsIcon()
                    }
                } else {
                    Spacer(modifier = Modifier.size(44.dp))
                }
            }
        }

        val coverModifier = Modifier.weight(1f, fill = false)
            .padding(vertical = 14.dp)
            .aspectRatio(1f)
            .fillMaxWidth(0.80f)
        if (swipePreviewCover != null) {
            swipePreviewCover(coverModifier)
        } else {
            AnimatedPlayerCover(
                state = state,
                modifier = coverModifier,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FullPlayerTrackInfo(
                state = state,
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                onOpenArtist = actions.onOpenArtist,
                controlModifier = controlModifier,
                animateTitle = !isPreview,
            )

            actions.onToggleFavorite?.let { toggleFavorite ->
                FavoriteButton(
                    isFavorite = state.isFavorite,
                    softFavoriteLevel = state.softFavoriteLevel,
                    modifier = controlModifier,
                    size = 48.dp,
                    onClick = toggleFavorite,
                )
            }
        }

        FullPlayerTimeline(
            state = state,
            onSeek = actions.onSeek,
            modifier = Modifier.padding(top = 10.dp).then(controlModifier),
            interactive = !isPreview,
        )

        val playButtonSize = if (isNarrow) 58.dp else 68.dp
        val skipButtonSize = if (isNarrow) 44.dp else 52.dp
        val sideSlotButtonSize = if (isNarrow) 38.dp else 44.dp
        val sideSlotIconSize = if (isNarrow) 20.dp else 24.dp
        val controlsSpacing = if (isNarrow) 8.dp else 16.dp

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = if (isNarrow) 4.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Левый слот (Перемешать) - симметричен правому слоту
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                PlayerShuffleButton(
                    state = state,
                    onToggle = actions.onToggleShuffle,
                    modifier = controlModifier,
                    size = sideSlotButtonSize,
                    iconSize = sideSlotIconSize,
                )
            }

            // 2. ЦЕНТРАЛЬНЫЙ БЛОК: Предыдущий + Play/Pause + Следующий (ВСЕГДА СТРОГО ПО ЦЕНТРУ ЭКРАНА)
            PlayerTransportControls(
                state, actions, skipButtonSize, playButtonSize, controlsSpacing, controlModifier,
            )

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                if (isPreview) {
                    val icon = when {
                        state.volume <= 0.001f -> Icons.AutoMirrored.Filled.VolumeMute
                        state.volume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                        else -> Icons.AutoMirrored.Filled.VolumeUp
                    }
                    Box(
                        modifier = Modifier.size(sideSlotButtonSize),
                        contentAlignment = Alignment.Center
                    ) {
                        VolumeButtonIcon(
                            icon, "Громкость", MaterialTheme.colorScheme.onSurfaceVariant,
                            sideSlotButtonSize, shuffleIconSize = sideSlotIconSize,
                        )
                    }
                } else {
                    DesktopVolumeControl(
                        volume = state.volume,
                        onVolumeChange = actions.onVolumeChange,
                        modifier = controlModifier,
                        buttonSize = sideSlotButtonSize,
                        bottomPlayerPadding = 0.dp,
                        shuffleIconSize = sideSlotIconSize,
                    )
                }
            }
        }

        FullPlayerAuxiliaryControls(
            state = state,
            actions = actions,
            isNarrow = isNarrow,
            controlModifier = controlModifier,
            onQueueOpened = onDismiss,
        )
    }
}

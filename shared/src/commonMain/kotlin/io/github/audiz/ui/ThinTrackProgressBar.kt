package io.github.audiz.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private const val MAX_EXTRAPOLATION_MS = 500.0
private const val SNAP_THRESHOLD_MS = 600.0
private const val DRIFT_CORRECTION_MS = 150.0
private const val MAX_FRAME_DELTA_MS = 100.0

/**
 * Интерполирует прогресс воспроизведения между редкими тиками [PlaybackManager] (250 мс)
 * через [withFrameNanos], чтобы полоса двигалась с частотой экрана без рекомпозиции дерева.
 * Читайте возвращаемую лямбду внутри draw-фазы (`Canvas` / `drawBehind`).
 */
@Composable
internal fun rememberSmoothProgress(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    trackKey: Any? = null,
    overrideFraction: Float? = null,
): () -> Float {
    val rawProgress = if (durationMs > 0L) {
        (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0).toFloat()
    } else {
        0f
    }
    if (overrideFraction != null) {
        val clamped = overrideFraction.coerceIn(0f, 1f)
        return { clamped }
    }
    if (!isPlaying || durationMs <= 0L) {
        return { rawProgress }
    }

    val progressState = remember(trackKey, durationMs) { mutableFloatStateOf(rawProgress) }
    val latestPositionMs by rememberUpdatedState(positionMs)

    LaunchedEffect(trackKey, durationMs) {
        val duration = durationMs.toDouble()
        var lastSeenPositionMs = latestPositionMs
        var anchorPosMs = lastSeenPositionMs.toDouble().coerceIn(0.0, duration)
        var renderedMs = anchorPosMs
        var anchorFrameNanos = 0L
        var prevFrameNanos = 0L
        progressState.floatValue = (renderedMs / duration).toFloat()

        while (true) {
            withFrameNanos { frameNanos ->
                val reported = latestPositionMs
                if (reported != lastSeenPositionMs) {
                    lastSeenPositionMs = reported
                    anchorPosMs = reported.toDouble().coerceIn(0.0, duration)
                    anchorFrameNanos = frameNanos
                } else if (anchorFrameNanos == 0L) {
                    anchorFrameNanos = frameNanos
                }

                val dtMs = if (prevFrameNanos == 0L) {
                    0.0
                } else {
                    ((frameNanos - prevFrameNanos) / 1_000_000.0).coerceIn(0.0, MAX_FRAME_DELTA_MS)
                }
                prevFrameNanos = frameNanos

                // Не экстраполируем от 0, пока аудио ещё не начало фактически продвигаться.
                if (lastSeenPositionMs == 0L) {
                    renderedMs = 0.0
                    progressState.floatValue = 0f
                    return@withFrameNanos
                }
                val elapsedSinceAnchorMs = ((frameNanos - anchorFrameNanos) / 1_000_000.0)
                    .coerceIn(0.0, MAX_EXTRAPOLATION_MS)
                val upper = minOf(duration, anchorPosMs + MAX_EXTRAPOLATION_MS)
                val targetMs = (anchorPosMs + elapsedSinceAnchorMs).coerceIn(0.0, upper)

                renderedMs = if (abs(targetMs - renderedMs) > SNAP_THRESHOLD_MS) {
                    targetMs
                } else {
                    val predicted = renderedMs + dtMs
                    val drift = targetMs - predicted
                    val alpha = (dtMs / DRIFT_CORRECTION_MS).coerceIn(0.0, 1.0)
                    (predicted + drift * alpha).coerceIn(renderedMs.coerceAtMost(upper), upper)
                }
                progressState.floatValue = (renderedMs / duration).toFloat()
            }
        }
    }

    return remember(progressState) { { progressState.floatValue } }
}

@Composable
fun ThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    barHeight: Dp = 2.5.dp,
    touchTargetHeight: Dp = 16.dp,
    onValueChangeFinished: ((Float) -> Unit)? = null,
    thumbSize: Dp = 0.dp,
    enabled: Boolean = true,
) {
    ThinSlider(
        valueProvider = { value },
        onValueChange = onValueChange,
        modifier = modifier,
        barHeight = barHeight,
        touchTargetHeight = touchTargetHeight,
        onValueChangeFinished = onValueChangeFinished,
        thumbSize = thumbSize,
        enabled = enabled,
    )
}

@Composable
fun ThinSlider(
    valueProvider: () -> Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    barHeight: Dp = 2.5.dp,
    touchTargetHeight: Dp = 16.dp,
    onValueChangeFinished: ((Float) -> Unit)? = null,
    thumbSize: Dp = 0.dp,
    enabled: Boolean = true,
) {
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    val interactiveModifier = if (enabled) {
        Modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val width = size.width
                    if (width > 0) {
                        var currentFraction = (down.position.x / width).coerceIn(0f, 1f)
                        currentOnValueChange(currentFraction)
                        val pointerId = down.id

                        var finished = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId }
                                if (change == null || !change.pressed) {
                                    finished = true
                                    currentOnValueChangeFinished?.invoke(currentFraction)
                                    break
                                }
                                change.consume()
                                currentFraction = (change.position.x / width).coerceIn(0f, 1f)
                                currentOnValueChange(currentFraction)
                            }
                        } finally {
                            if (!finished) {
                                currentOnValueChangeFinished?.invoke(currentFraction)
                            }
                        }
                    }
                }
            }
    } else {
        Modifier
    }

    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeColor = MaterialTheme.colorScheme.primary

    Canvas(
        modifier = modifier
            .height(touchTargetHeight)
            .then(interactiveModifier)
    ) {
        val fraction = valueProvider().coerceIn(0f, 1f)
        val barHeightPx = barHeight.toPx()
        val barTop = (size.height - barHeightPx) / 2f
        val cornerRadius = CornerRadius(barHeightPx / 2f)

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(0f, barTop),
            size = Size(size.width, barHeightPx),
            cornerRadius = cornerRadius,
        )
        val activeWidth = size.width * fraction
        if (activeWidth > 0f) {
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(0f, barTop),
                size = Size(activeWidth, barHeightPx),
                cornerRadius = cornerRadius,
            )
        }
        val thumbPx = thumbSize.toPx()
        if (thumbPx > 0f) {
            val radius = minOf(thumbPx, size.width) / 2f
            val centerX = activeWidth.coerceIn(radius, (size.width - radius).coerceAtLeast(radius))
            drawCircle(
                color = activeColor,
                radius = radius,
                center = Offset(centerX, size.height / 2f),
            )
        }
    }
}

@Composable
fun ThinTrackProgressBar(
    playbackPositionMs: Long,
    playbackDurationMs: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = false,
    trackKey: Any? = null,
) {
    var dragProgress by remember { mutableStateOf<Float?>(null) }

    val progressProvider = rememberSmoothProgress(
        positionMs = playbackPositionMs,
        durationMs = playbackDurationMs,
        isPlaying = isPlaying,
        trackKey = trackKey,
        overrideFraction = dragProgress,
    )

    ThinSlider(
        valueProvider = progressProvider,
        onValueChange = { dragProgress = it },
        onValueChangeFinished = { finalFraction ->
            if (playbackDurationMs > 0) {
                onSeek((finalFraction * playbackDurationMs).toLong())
            }
            dragProgress = null
        },
        modifier = modifier.fillMaxWidth(),
        barHeight = 2.dp,
        touchTargetHeight = 12.dp
    )
}

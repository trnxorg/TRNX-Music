package io.github.audiz.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import kotlinx.coroutines.isActive
import io.github.audiz.dsp.AudioVisualizer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun FilledIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    shape: Shape = CircleShape,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "filledBtnScale"
    )

    Row(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(shape)
            .background(containerColor, shape)
            .clickable(
                enabled = !isLoading,
                interactionSource = interactionSource,
                onClick = onClick
            )
            .let { if (!isLoading) it.pointerHoverIcon(PointerIcon.Hand) else it },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.45f),
                strokeWidth = if (size < 28.dp) 1.8.dp else 2.5.dp,
                color = contentColor
            )
        } else {
            Icon(icon, contentDescription = contentDescription, tint = contentColor, modifier = Modifier.size(size * 0.5f))
        }
    }
}

@Composable
fun OutlineIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    shape: Shape = CircleShape,
    borderColor: Color = MaterialTheme.colorScheme.outline,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "outlineBtnScale"
    )

    Row(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(shape)
            .border(0.5.dp, borderColor, shape)
            .clickable(
                enabled = !isLoading,
                interactionSource = interactionSource,
                onClick = onClick
            )
            .let { if (!isLoading) it.pointerHoverIcon(PointerIcon.Hand) else it },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.55f),
                strokeWidth = if (size < 24.dp) 1.5.dp else 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Icon(icon, contentDescription = contentDescription, tint = contentColor, modifier = Modifier.size(size * 0.44f))
        }
    }
}

@Composable
fun GhostIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp? = null,
    shape: Shape = CircleShape,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "ghostBtnScale"
    )

    Row(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                enabled = enabled,
                onClick = onClick
            )
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = contentDescription, tint = if (enabled) contentColor else contentColor.copy(alpha = contentColor.alpha * 0.38f), modifier = Modifier.size(iconSize ?: (size * 0.55f)))
    }
}

@Composable
fun TintedToggleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    onClick: () -> Unit
) {
    val bg = if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent
    val tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "toggleBtnScale"
    )

    Row(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(RoundedCornerShape(8.dp))
            .background(bg, RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = interactionSource,
                onClick = onClick
            )
            .pointerHoverIcon(PointerIcon.Hand),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

@Composable
fun DownloadStateButton(
    isDownloaded: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    onClick: () -> Unit
) {
    if (isDownloaded) {
        FilledIconButton(
            icon = Icons.Filled.Check,
            contentDescription = "Downloaded",
            containerColor = Color(0xFF1D9E75),
            contentColor = Color.White,
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    } else {
        OutlineIconButton(
            icon = Icons.Filled.Download,
            contentDescription = "Download",
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    }
}

private fun buildMaterialHeartPath(w: Float, h: Float): Path {
    val sx = w / 24f
    val sy = h / 24f
    return Path().apply {
        moveTo(12f * sx, 21.35f * sy)
        lineTo(10.55f * sx, 20.03f * sy)
        cubicTo(5.4f * sx, 15.36f * sy, 2f * sx, 12.28f * sy, 2f * sx, 8.5f * sy)
        cubicTo(2f * sx, 5.42f * sy, 4.42f * sx, 3f * sy, 7.5f * sx, 3f * sy)
        cubicTo(9.24f * sx, 3f * sy, 10.91f * sx, 3.81f * sy, 12f * sx, 5.09f * sy)
        cubicTo(13.09f * sx, 3.81f * sy, 14.76f * sx, 3f * sy, 16.5f * sx, 3f * sy)
        cubicTo(19.58f * sx, 3f * sy, 22f * sx, 5.42f * sy, 22f * sx, 8.5f * sy)
        cubicTo(22f * sx, 12.28f * sy, 18.6f * sx, 15.36f * sy, 13.45f * sx, 20.04f * sy)
        close()
    }
}

@Composable
fun SoftFavoriteHeartIcon(
    level: Float,
    contentDescription: String,
    modifier: Modifier = Modifier,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    baseColor: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
) {
    val clamped = level.coerceIn(0f, 1f)
    val outlineTint = lerp(baseColor, accentColor, 0.30f + 0.70f * clamped)
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (clamped > 0f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val heart = buildMaterialHeartPath(size.width, size.height)
                val minDim = minOf(size.width, size.height)
                // Внутри clipPath наружная половина Stroke обрезается, оставляя свечение только по внутреннему кольцу.
                val maxInnerWidth = minDim * (0.14f + 0.34f * clamped)
                clipPath(heart) {
                    drawPath(
                        path = heart,
                        color = accentColor.copy(alpha = 0.08f + 0.14f * clamped),
                        style = Stroke(width = maxInnerWidth, join = StrokeJoin.Round),
                    )
                    drawPath(
                        path = heart,
                        color = accentColor.copy(alpha = 0.12f + 0.22f * clamped),
                        style = Stroke(width = maxInnerWidth * 0.65f, join = StrokeJoin.Round),
                    )
                    drawPath(
                        path = heart,
                        color = accentColor.copy(alpha = 0.18f + 0.30f * clamped),
                        style = Stroke(width = maxInnerWidth * 0.32f, join = StrokeJoin.Round),
                    )
                }
            }
        }
        Icon(
            imageVector = Icons.Filled.FavoriteBorder,
            contentDescription = contentDescription,
            tint = outlineTint,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
fun FavoriteButton(
    isFavorite: Boolean,
    softFavoriteLevel: Float = 0f,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    onClick: () -> Unit
) {
    if (isFavorite) {
        FilledIconButton(
            icon = Icons.Filled.Favorite,
            contentDescription = "Favorited",
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    } else if (softFavoriteLevel > 0f) {
        val clamped = softFavoriteLevel.coerceIn(0f, 1f)
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (isPressed) 0.88f else 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessLow
            ),
            label = "softFavoriteScale"
        )
        val accent = MaterialTheme.colorScheme.primary
        val borderColor = MaterialTheme.colorScheme.outline
        val iconTint = lerp(
            MaterialTheme.colorScheme.onSurfaceVariant,
            accent,
            0.25f + 0.55f * clamped,
        )
        Box(
            modifier = modifier
                .size(size)
                .scale(scale)
                .clip(CircleShape)
                .drawBehind {
                    val radius = minOf(this.size.width, this.size.height) / 2f
                    if (radius > 0f) {
                        val clearStop = 0.46f - 0.28f * clamped
                        val midStop = 0.74f - 0.16f * clamped
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.0f to Color.Transparent,
                                clearStop to accent.copy(alpha = 0.01f + 0.06f * clamped),
                                midStop to accent.copy(alpha = 0.07f + 0.22f * clamped),
                                0.90f to accent.copy(alpha = 0.14f + 0.34f * clamped),
                                1.0f to accent.copy(alpha = 0.24f + 0.46f * clamped),
                                center = center,
                                radius = radius,
                            ),
                            radius = radius,
                            center = center,
                        )
                    }
                }
                .border(0.5.dp, borderColor, CircleShape)
                .clickable(interactionSource = interactionSource, onClick = onClick)
                .pointerHoverIcon(PointerIcon.Hand),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.FavoriteBorder,
                contentDescription = "Часто слушаете · добавить в любимые",
                tint = iconTint,
                modifier = Modifier.size(size * 0.44f),
            )
        }
    } else {
        OutlineIconButton(
            icon = Icons.Filled.FavoriteBorder,
            contentDescription = "Favorite",
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    }
}

/** 3-state repeat cycle: off -> all -> one -> off. */
enum class RepeatMode3 { OFF, ALL, ONE }

@Composable
fun RepeatButton(
    mode: RepeatMode3,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    onClick: () -> Unit
) {
    TintedToggleButton(
        icon = if (mode == RepeatMode3.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
        contentDescription = "Repeat: ${mode.name.lowercase()}",
        isActive = mode != RepeatMode3.OFF,
        size = size,
        modifier = modifier,
        onClick = onClick
    )
}

enum class ContentType { ARTIST, ALBUM, TRACK, PLAYLIST }

@Composable
fun ContentTypeIcon(
    type: ContentType,
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
) {
    val icon = when (type) {
        ContentType.ARTIST -> Icons.Filled.Person
        ContentType.ALBUM -> Icons.Filled.Album
        ContentType.TRACK -> Icons.Filled.MusicNote
        ContentType.PLAYLIST -> Icons.AutoMirrored.Filled.PlaylistPlay
    }
    Icon(icon, contentDescription = type.name.lowercase(), tint = tint, modifier = modifier.size(size))
}

@Composable
fun VolumeIcon(
    volume: Float,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val icon = when {
        volume <= 0.001f -> Icons.AutoMirrored.Filled.VolumeMute
        volume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
        else -> Icons.AutoMirrored.Filled.VolumeUp
    }
    Icon(icon, contentDescription = "Volume", tint = tint, modifier = modifier.size(size))
}

@Composable
fun VolumeButton(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp
) {
    var lastNonZeroVolume by remember { mutableStateOf(0.7f) }
    if (volume > 0.001f) {
        lastNonZeroVolume = volume
    }

    val icon = when {
        volume <= 0.001f -> Icons.AutoMirrored.Filled.VolumeMute
        volume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
        else -> Icons.AutoMirrored.Filled.VolumeUp
    }

    Box(
        modifier = modifier
            .size(size)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    if (volume > 0.001f) {
                        onVolumeChange(0f)
                    } else {
                        onVolumeChange(lastNonZeroVolume)
                    }
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = "Volume",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(size * 0.85f)
        )
    }
}

@Composable
fun NowPlayingIndicator(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    barWidth: Dp = 2.8.dp,
    barSpacing: Dp = 1.6.dp,
    maxHeight: Dp = 16.dp
) {
    var frame by remember { mutableStateOf(AudioVisualizer.advanceFrame(0.016f, isPlaying)) }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            frame = AudioVisualizer.advanceFrame(0.016f, false)
        } else {
            val ticker = DecorFrameTicker()
            while (isActive) {
                ticker.awaitFrame { _, dt ->
                    frame = AudioVisualizer.advanceFrame(dt.coerceIn(0.005f, 0.05f), true)
                }
            }
        }
    }

    val totalWidth = (barWidth * 5) + (barSpacing * 4)

    Canvas(
        modifier = modifier.size(width = totalWidth, height = maxHeight)
    ) {
        val maxH = size.height
        val w = barWidth.toPx()
        val spacing = barSpacing.toPx()
        val peakH = 1.6.dp.toPx()

        val levels = frame.levels
        val peakCaps = frame.peakCaps

        for (i in 0 until 5) {
            val level = if (i < levels.size) levels[i] else AudioVisualizer.RESTING_LEVEL
            val minH = 1.5.dp.toPx()
            val h = (maxH * level.coerceIn(0.04f, 1f)).coerceAtLeast(minH)
            val x = i * (w + spacing)
            val y = maxH - h

            drawRect(
                color = color,
                topLeft = Offset(x, y),
                size = Size(w, h)
            )

            if (i < peakCaps.size) {
                val peakLevel = peakCaps[i]
                val targetPeakY = (maxH - (maxH * peakLevel.coerceIn(0.04f, 1f))).coerceIn(0f, maxH - peakH)
                val peakY = targetPeakY.coerceAtMost(y - 1.2f).coerceAtLeast(0f)
                if (y - peakY >= 0.5f) {
                    drawRect(
                        color = color.copy(alpha = 0.95f),
                        topLeft = Offset(x, peakY),
                        size = Size(w, peakH)
                    )
                }
            }
        }
    }
}

@Composable
fun QualityChip(
    bitrateKbps: Int,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    height: Dp = size,
    hqThreshold: Int = 256
) {
    val isHq = bitrateKbps >= hqThreshold
    val containerColor = if (isHq) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }
    val contentColor = if (isHq) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (isHq) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    }

    val bitrateText = if (bitrateKbps >= 1000) "${bitrateKbps / 1000}M" else "${bitrateKbps}k"

    Box(
        modifier = modifier
            .height(height)
            .background(containerColor, CircleShape)
            .border(0.5.dp, borderColor, CircleShape)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = if (isHq) "HQ" else "LQ",
                color = contentColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "•",
                color = contentColor.copy(alpha = 0.5f),
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = bitrateText,
                color = contentColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun TopBarIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    outlined: Boolean = false,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    if (outlined) {
        OutlineIconButton(
            icon = icon,
            contentDescription = contentDescription,
            size = size,
            shape = RoundedCornerShape(10.dp),
            modifier = modifier,
            isLoading = isLoading,
            onClick = onClick
        )
    } else {
        GhostIconButton(
            icon = icon,
            contentDescription = contentDescription,
            size = size,
            shape = RoundedCornerShape(10.dp),
            modifier = modifier,
            onClick = onClick
        )
    }
}

@Composable
fun TransportBar(
    isPlaying: Boolean,
    onShuffleClick: () -> Unit,
    onPrevClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
    isShuffleActive: Boolean = false,
    spacing: Dp = 6.dp,
    secondaryButtonSize: Dp = 30.dp
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GhostIconButton(
            icon = Icons.Filled.Shuffle,
            contentDescription = "Shuffle",
            size = secondaryButtonSize,
            contentColor = if (isShuffleActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            onClick = onShuffleClick
        )
        OutlineIconButton(
            icon = Icons.Filled.SkipPrevious,
            contentDescription = "Previous",
            size = 36.dp,
            onClick = onPrevClick
        )
        FilledIconButton(
            icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (isPlaying) "Pause" else "Play",
            size = 52.dp,
            onClick = onPlayPauseClick
        )
        OutlineIconButton(
            icon = Icons.Filled.SkipNext,
            contentDescription = "Next",
            size = 36.dp,
            onClick = onNextClick
        )
        OutlineIconButton(
            icon = Icons.Filled.Settings,
            contentDescription = "Settings",
            size = 36.dp,
            onClick = onSettingsClick
        )
    }
}

/**
 * Кнопка сохранения трека на диск в нижнем плеере (Вариант 1):
 * - Если трек не скачан: контурная дискета (клик -> скачивание в библиотеку).
 * - Если скачивается: круговой индикатор загрузки.
 * - Если сохранен: залитая дискета (клик -> удаление из библиотеки).
 */
@Composable
fun RecordToDiskButton(
    isSaved: Boolean,
    isSaving: Boolean = false,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    onClick: () -> Unit
) {
    if (isSaving) {
        Box(
            modifier = modifier
                .size(size)
                .border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.55f),
                strokeWidth = if (size < 24.dp) 1.5.dp else 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    } else if (isSaved) {
        FilledIconButton(
            icon = Icons.Filled.Save,
            contentDescription = "Сохранено на диск (нажмите для удаления)",
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    } else {
        OutlineIconButton(
            icon = Icons.Filled.Save,
            contentDescription = "Сохранить на диск",
            size = size,
            modifier = modifier,
            onClick = onClick
        )
    }
}

@Composable
fun ShareTrackButton(
    isSharing: Boolean = false,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    onClick: () -> Unit
) {
    var justCopied by remember { mutableStateOf(false) }

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(1500)
            justCopied = false
        }
    }

    val containerColor = if (justCopied) {
        Color(0xFF1D9E75).copy(alpha = 0.2f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }
    val contentColor = if (justCopied) {
        Color(0xFF1D9E75)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (justCopied) {
        Color(0xFF1D9E75).copy(alpha = 0.6f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    }

    Box(
        modifier = modifier
            .size(size)
            .pointerHoverIcon(PointerIcon.Hand)
            .background(containerColor, CircleShape)
            .border(0.5.dp, borderColor, CircleShape)
            .clickable(
                enabled = !isSharing,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    justCopied = true
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isSharing) {
            CircularProgressIndicator(
                modifier = Modifier.size(size * 0.55f),
                strokeWidth = if (size < 24.dp) 1.5.dp else 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else if (justCopied) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Ссылка скопирована",
                tint = contentColor,
                modifier = Modifier.size(size * 0.55f)
            )
        } else {
            Icon(
                imageVector = Icons.Filled.Share,
                contentDescription = "Поделиться треком",
                tint = contentColor,
                modifier = Modifier.size(size * 0.52f)
            )
        }
    }
}

@Composable
fun AddToPlaylistPlayerButton(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    enabled: Boolean = true,
    isInPlaylist: Boolean = false,
    playlistCount: Int = 0,
    onClick: () -> Unit
) {
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
        isInPlaylist -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        isInPlaylist -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)
        isInPlaylist -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    }

    val description = when {
        !isInPlaylist -> "Добавить в плейлист"
        playlistCount > 1 -> "В плейлистах ($playlistCount)"
        else -> "В плейлисте"
    }

    Box(
        modifier = modifier
            .size(size)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .background(containerColor, CircleShape)
            .border(0.5.dp, borderColor, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isInPlaylist) Icons.AutoMirrored.Filled.PlaylistAddCheck else Icons.AutoMirrored.Filled.PlaylistAdd,
            contentDescription = description,
            tint = contentColor,
            modifier = Modifier.size(size * 0.58f)
        )
    }
}

@Composable
fun PlayerButtonsDemo() {
    var isPlaying by remember { mutableStateOf(true) }
    var isDownloaded by remember { mutableStateOf(false) }
    var isFavorite by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableStateOf(RepeatMode3.OFF) }
    var recordToDisk by remember { mutableStateOf(true) }

    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        TopBarIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = {})
        TopBarIconButton(Icons.Filled.Search, "Search", outlined = true, onClick = {})
        TopBarIconButton(Icons.Filled.FilterList, "Filter", outlined = true, onClick = {})
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ContentTypeIcon(ContentType.ARTIST)
        ContentTypeIcon(ContentType.ALBUM)
        ContentTypeIcon(ContentType.TRACK)
        QualityChip(bitrateKbps = 320)
        QualityChip(bitrateKbps = 128)
        NowPlayingIndicator(isPlaying = isPlaying)
    }

    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        DownloadStateButton(isDownloaded, onClick = { isDownloaded = !isDownloaded })
        FavoriteButton(isFavorite, onClick = { isFavorite = !isFavorite })
        RepeatButton(repeatMode, onClick = {
            repeatMode = when (repeatMode) {
                RepeatMode3.OFF -> RepeatMode3.ALL
                RepeatMode3.ALL -> RepeatMode3.ONE
                RepeatMode3.ONE -> RepeatMode3.OFF
            }
        })
        RecordToDiskButton(isSaved = recordToDisk, onClick = { recordToDisk = !recordToDisk })
    }

    TransportBar(
        isPlaying = isPlaying,
        onShuffleClick = {},
        onPrevClick = {},
        onPlayPauseClick = { isPlaying = !isPlaying },
        onNextClick = {},
        onSettingsClick = {}
    )
}

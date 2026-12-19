package io.github.audiz.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.audiz.models.NewReleaseAlbum
import io.github.audiz.wave.WaveEngineSource

@Composable
internal fun homeIconTint(color: Color): Color {
    val colors = MaterialTheme.colorScheme
    val neutralWeight = if (colors.surface.luminance() < 0.5f) 0.22f else 0.34f
    return lerp(color, colors.onSurfaceVariant, neutralWeight)
}

@Composable
internal fun ShadowedIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    tint: Color,
    shadow: Shadow?,
    modifier: Modifier = Modifier,
) {
    if (shadow == null) {
        Icon(imageVector = imageVector, contentDescription = contentDescription, tint = tint, modifier = modifier)
    } else {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = imageVector,
                contentDescription = null,
                tint = shadow.color.copy(alpha = shadow.color.alpha * 0.55f),
                modifier = modifier.offset(y = 0.75.dp),
            )
            Icon(imageVector = imageVector, contentDescription = contentDescription, tint = tint, modifier = modifier)
        }
    }
}

private fun DrawScope.drawEqualizerBars(color: Color, offsetY: Float = 0f) {
    val tops = floatArrayOf(0.52f, 0.28f, 0.02f, 0.24f, 0.52f)
    val bottoms = floatArrayOf(0.82f, 0.82f, 0.92f, 1.00f, 0.82f)
    val count = tops.size
    val barWidth = size.width * 0.1075f
    val gap = size.width * 0.0975f
    val totalWidth = barWidth * count + gap * (count - 1)
    val startX = (size.width - totalWidth) / 2f
    val radius = CornerRadius(barWidth / 2f, barWidth / 2f)

    for (i in 0 until count) {
        val top = size.height * tops[i]
        val bottom = size.height * bottoms[i]
        val barHeight = (bottom - top).coerceAtLeast(barWidth)
        val left = startX + i * (barWidth + gap)
        drawRoundRect(
            color = color,
            topLeft = Offset(left, top + offsetY),
            size = Size(barWidth, barHeight),
            cornerRadius = radius,
        )
    }
}

@Composable
internal fun WaveEqualizerIcon(
    color: Color,
    shadow: Shadow? = null,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (shadow != null) {
            drawEqualizerBars(
                color = shadow.color.copy(alpha = shadow.color.alpha * 0.55f),
                offsetY = 0.75.dp.toPx(),
            )
        }
        drawEqualizerBars(color = color)
    }
}

@Composable
internal fun WaveSourcePill(
    source: WaveEngineSource,
    modifier: Modifier = Modifier,
    emphasized: Boolean = true,
    compact: Boolean = false,
    isFallback: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val tint = if (isFallback) colors.primary.shiftAccentHue() else colors.primary
    val fg = if (emphasized) tint else colors.onSurfaceVariant
    val bg = if (emphasized) tint.copy(alpha = 0.14f) else colors.surfaceContainerHigh.copy(alpha = 0.7f)
    val border = if (emphasized) tint.copy(alpha = 0.4f) else colors.outlineVariant.copy(alpha = 0.35f)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(if (compact) 5.dp else 6.dp),
        color = bg,
        border = BorderStroke(0.75.dp, border),
    ) {
        Text(
            text = if (compact) source.compactBadgeLabel else source.badgeLabel,
            modifier = Modifier.padding(
                horizontal = if (compact) 4.dp else 6.dp,
                vertical = if (compact) 0.5.dp else 1.dp,
            ),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (compact) 9.sp else 10.sp,
                lineHeight = if (compact) 11.sp else 13.sp,
            ),
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun HomeReleaseMiniCard(
    title: String,
    artistLine: String?,
    coverUri: String?,
    compactCoverHeight: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    youtube: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val cover = rememberCoverBitmap(coverUri, size = 200)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = if (compactCoverHeight) {
                Modifier.fillMaxWidth().height(112.dp)
            } else {
                Modifier.fillMaxWidth().aspectRatio(1f)
            },
            shape = RoundedCornerShape(11.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (cover != null) {
                    Image(
                        bitmap = cover,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Album,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(24.dp),
                    )
                }
                if (youtube) {
                    Text(
                        text = "YT",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            lineHeight = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
        }
        Column(
            modifier = Modifier.padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (artistLine != null) {
                Text(
                    text = artistLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun HomeSectionHeading(title: String) {
    Text(
        title,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleSmall.copy(shadow = LocalHeroTextShadow.current),
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun HomeListSurface(
    coverUri: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val coverBitmap = if (LocalHomeRowCoversEnabled.current && !coverUri.isNullOrBlank()) rememberCoverBitmap(coverUri, size = 400) else null
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = wallpaperPanelColor(colors.surfaceContainerLow),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Box(modifier = Modifier.fillMaxWidth().clipToBounds()) {
            if (coverBitmap != null) {
                HomeRightEdgeCoverOverlay(coverBitmap = coverBitmap, isDark = isDark)
            }
            Column(content = content)
        }
    }
}

@Composable
internal fun HomeListDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 39.dp, end = 10.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f),
    )
}

@Composable
internal fun HomeNavigationRow(
    title: String,
    icon: ImageVector,
    subtitle: String? = null,
    count: Int? = null,
    statusColor: Color? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    background: Color = Color.Transparent,
    coverUri: String? = null,
    onClick: () -> Unit,
) {
    val coverBitmap = if (LocalHomeRowCoversEnabled.current && !coverUri.isNullOrBlank()) rememberCoverBitmap(coverUri, size = 200) else null
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .clipToBounds()
            .clickable(role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand),
    ) {
        if (coverBitmap != null) {
            HomeRightEdgeCoverOverlay(coverBitmap = coverBitmap, isDark = isDark)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (coverBitmap != null) 42.dp else 39.dp)
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            count?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            statusColor?.let { Box(Modifier.size(6.dp).background(it, CircleShape)) }
            Icon(
                Icons.Filled.ChevronRight,
                contentDescription = null,
                tint = if (coverBitmap != null) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun BoxScope.HomeRightEdgeCoverOverlay(
    coverBitmap: ImageBitmap,
    isDark: Boolean,
) {
    Box(
        modifier = Modifier
            .matchParentSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color.Transparent,
                        (if (isDark) 0.34f else 0.40f) to Color.Transparent,
                        0.66f to Color.Black.copy(alpha = if (isDark) 0.66f else 0.70f),
                        1.0f to Color.Black.copy(alpha = if (isDark) 0.94f else 0.96f),
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    ) {
        Image(
            bitmap = coverBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth(0.68f)
                .fillMaxHeight()
                .align(Alignment.CenterEnd),
        )
    }
}

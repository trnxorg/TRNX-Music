package io.github.audiz.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val LocalHomeRowCoversEnabled = compositionLocalOf { true }
internal val LocalHeroTextShadow = compositionLocalOf<Shadow?> { null }

@Composable
internal fun HomeHeroCoverBackdrop(
    coverBitmap: ImageBitmap?,
    heightDp: Dp,
    unscrolledHeightDp: Dp,
    modifier: Modifier = Modifier,
) {
    val scrimAlpha by animateFloatAsState(
        targetValue = if (coverBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "HomeHeroScrimAlpha",
    )
    if ((coverBitmap == null && scrimAlpha <= 0.001f) || heightDp <= 1.dp) return
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val imageHeight = maxOf(unscrolledHeightDp, heightDp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp)
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Black,
                        0.38f to Color.Black.copy(alpha = 0.98f),
                        0.56f to Color.Black.copy(alpha = 0.84f),
                        0.72f to Color.Black.copy(alpha = 0.56f),
                        0.86f to Color.Black.copy(alpha = 0.24f),
                        0.95f to Color.Black.copy(alpha = 0.06f),
                        1.0f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    ) {
        Crossfade(
            targetState = coverBitmap,
            animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
            modifier = Modifier
                .fillMaxWidth()
                .requiredHeight(imageHeight)
                .align(Alignment.TopCenter),
            label = "HomeHeroCoverCrossfade",
        ) { bitmap ->
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (scrimAlpha > 0.001f) {
            val scrimBrush = remember(isDark, colors.background) {
                if (isDark) {
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.18f),
                        0.38f to Color.Black.copy(alpha = 0.28f),
                        0.72f to Color.Black.copy(alpha = 0.42f),
                        1.0f to Color.Black.copy(alpha = 0.56f),
                    )
                } else {
                    Brush.verticalGradient(
                        0.0f to colors.background.copy(alpha = 0.08f),
                        0.40f to colors.background.copy(alpha = 0.20f),
                        0.72f to colors.background.copy(alpha = 0.40f),
                        1.0f to colors.background.copy(alpha = 0.62f),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = scrimAlpha }
                    .background(scrimBrush)
            )
        }
    }
}

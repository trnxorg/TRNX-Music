package io.github.audiz.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.audiz.DispatcherIO
import io.github.audiz.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import yandexmusicdownloader.shared.generated.resources.Res

internal data class BackgroundArtwork(
    val file: String,
    val glow: Color? = null,
    val darkThemeStrength: Float = 1f,
)

private val artworkCache = mutableMapOf<String, ImageBitmap>()
private val artworkCacheLock = Mutex()

@Composable
internal fun Modifier.artworkWallpaper(pattern: BackgroundPattern, preview: Boolean): Modifier {
    val artwork = pattern.artwork ?: return this
    val bitmap by key(artwork.file) {
        produceState<ImageBitmap?>(null) {
            value = withContext(DispatcherIO) {
                artworkCacheLock.withLock {
                    try {
                        artworkCache.getOrPut(artwork.file) {
                            Res.readBytes("files/wallpapers/${artwork.file}").decodeToImageBitmap()
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        AppLogger.e("BackgroundArtwork", "Не удалось прочитать встроенный фон ${artwork.file}", error)
                        null
                    }
                }
            }
        }
    }
    val image = bitmap ?: return this
    val background = MaterialTheme.colorScheme.background
    val darkTheme = background.luminance() < 0.5f
    if (pattern.tileSize == 0) {
        val opacity = when {
            preview -> 0.95f
            darkTheme -> 0.62f
            else -> 0.14f
        }
        return croppedWallpaper(image, opacity, fadeColor = background.takeUnless { preview })
    }

    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val tilePixels = with(density) { (pattern.tileSize.dp * if (preview) 0.48f else 1f).roundToPx().coerceAtLeast(1) }
    val rasterSize = minOf(tilePixels, 640)
    val brush = remember(image, density, direction, rasterSize) {
        // Filter the repeat once per density so resizing the window only draws more or fewer tiles.
        val tile = ImageBitmap(rasterSize, rasterSize)
        val tileExtent = Size(rasterSize.toFloat(), rasterSize.toFloat())
        CanvasDrawScope().draw(density, direction, Canvas(tile), tileExtent) {
            drawImage(image, dstSize = IntSize(rasterSize, rasterSize), filterQuality = FilterQuality.Medium)
        }
        ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
    }
    val strength = if (darkTheme) artwork.darkThemeStrength else 1f
    val opacity = when {
        preview -> 0.85f
        darkTheme -> 0.43f
        else -> 0.33f
    } * strength
    val ink = remember(darkTheme) {
        if (darkTheme) null else ColorFilter.colorMatrix(
            ColorMatrix().apply { setToScale(0.45f, 0.45f, 0.45f, 1f) },
        )
    }
    return drawWithCache {
        val scale = tilePixels.toFloat() / rasterSize
        val unscaledBounds = Size(size.width / scale, size.height / scale)
        val glow = artwork.glow?.let {
            val glowOpacity = (if (darkTheme) 0.15f else 0.06f) * strength
            Brush.verticalGradient(
                colors = listOf(Color.Transparent, it.copy(alpha = glowOpacity), Color.Transparent),
            )
        }
        onDrawBehind {
            if (glow != null) drawRect(glow)
            scale(scale, pivot = Offset.Zero) {
                drawRect(brush, size = unscaledBounds, alpha = opacity, colorFilter = ink)
            }
        }
    }
}

internal fun Modifier.croppedWallpaper(
    image: ImageBitmap, opacity: Float, fadeColor: Color? = null, dimPercent: Int = 0,
): Modifier =
    drawWithCache {
        // Crop to the measured bounds so a wallpaper cannot resize the content it decorates.
        val painter = BitmapPainter(image)
        val factor = maxOf(size.width / image.width, size.height / image.height)
        val paintedSize = Size(image.width * factor, image.height * factor)
        val left = (size.width - paintedSize.width) / 2f
        val top = (size.height - paintedSize.height) / 2f
        val fade = fadeColor?.let {
            Brush.verticalGradient(
                0.50f to it.copy(alpha = 0f),
                1f to it.copy(alpha = 0.68f),
            )
        }
        onDrawBehind {
            clipRect {
                translate(left, top) {
                    with(painter) { draw(paintedSize, alpha = opacity) }
                }
            }
            // Dim the image itself. Reducing its opacity would let the theme tint it.
            if (dimPercent > 0) drawRect(Color.Black, alpha = dimPercent.coerceAtMost(100) / 100f)
            if (fade != null) drawRect(fade)
        }
    }

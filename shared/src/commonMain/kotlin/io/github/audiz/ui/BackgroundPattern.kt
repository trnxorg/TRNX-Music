package io.github.audiz.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

enum class BackgroundPattern(
    val key: String,
    val title: String,
    internal val tileSize: Int,
    internal val artwork: BackgroundArtwork? = null,
) {
    Plain("plain", "Однотонный", 0),
    Music("music", "Музыкальные значки", 144),
    Dots("dots", "Точки", 72),
    Records("records", "Пластинки", 112),
    Bricks("bricks", "Мелкая плитка", 96),
    Weave("weave", "Плетение", 96),
    Hexagons("hexagons", "Шестиугольники", 112),
    Pixels("pixels", "Пиксельная россыпь", 96),
    Equalizer("equalizer", "Эквалайзер", 112),
    Diamonds("diamonds", "Ромбы", 96),
    Contours("contours", "Контуры", 224),
    VinylGrooves("vinyl_grooves", "Виниловые дуги", 240),
    LilacSketches("lilac_sketches", "Сиреневые зарисовки", 300, BackgroundArtwork("sketches.png", darkThemeStrength = 0.65f)),
    Cats("cats", "Коты", 288, BackgroundArtwork("cats.png")),
    ColorDoodles("color_doodles", "Цветные значки", 320, BackgroundArtwork("color_doodles.png", Color(0xFF536883), darkThemeStrength = 0.88f)),
    Instruments("instruments", "Инструменты", 320, BackgroundArtwork("instruments.png")),
    DarkFoliage("dark_foliage", "Тёмная листва", 0, BackgroundArtwork("foliage.jpg")),
    TealGeometry("teal_geometry", "Бирюзовая геометрия", 320, BackgroundArtwork("geometry.png", Color(0xFF16736F))),
    MicroDoodles("micro_doodles", "Бирюзовые рисунки", 480, BackgroundArtwork("petrol_doodles.png", Color(0xFF16736F), darkThemeStrength = 0.60f)),
    CustomImage("custom_image", "Своё изображение", 0);

    companion object {
        fun fromKey(key: String?): BackgroundPattern = entries.firstOrNull { it.key == key } ?: Plain
    }
}

internal val LocalBackgroundPattern = compositionLocalOf { BackgroundPattern.Plain }
internal val LocalCustomWallpaper = compositionLocalOf<ImageBitmap?> { null }
internal val LocalWallpaperDim = compositionLocalOf { 0 }

@Composable
internal fun wallpaperPanelColor(color: Color): Color =
    if (LocalBackgroundPattern.current == BackgroundPattern.Plain) color else color.copy(alpha = 0.68f)

@Composable
internal fun Modifier.appWallpaper(): Modifier = backgroundPattern(image = LocalCustomWallpaper.current)

@Composable
internal fun Modifier.backgroundPattern(
    pattern: BackgroundPattern = LocalBackgroundPattern.current,
    preview: Boolean = false,
    image: ImageBitmap? = null,
): Modifier {
    if (pattern == BackgroundPattern.Plain) return this
    if (pattern == BackgroundPattern.CustomImage) {
        return if (image == null) this else croppedWallpaper(image, opacity = 1f, dimPercent = LocalWallpaperDim.current)
    }
    if (pattern.artwork != null) return artworkWallpaper(pattern, preview)
    val ink = MaterialTheme.colorScheme.onBackground.copy(alpha = if (preview) 0.21f else 0.09f)
    return drawWithCache {
        // Rasterize one repeat per draw cache. A shader covers the screen without looping over tiles.
        val tilePixels = (pattern.tileSize.dp * if (preview) 0.55f else 1f).roundToPx().coerceAtLeast(1)
        val tile = ImageBitmap(tilePixels, tilePixels)
        val tileExtent = Size(tilePixels.toFloat(), tilePixels.toFloat())
        CanvasDrawScope().draw(this, layoutDirection, Canvas(tile), tileExtent) {
            scale(tileExtent.width / PatternSize, pivot = Offset.Zero) {
                drawTile(pattern, ink)
            }
        }
        val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
        onDrawBehind { drawRect(brush) }
    }
}

private const val PatternSize = 96f

private fun DrawScope.drawTile(pattern: BackgroundPattern, ink: Color) {
    val outline = Stroke(width = 0.85f)
    when (pattern) {
        BackgroundPattern.Plain, BackgroundPattern.CustomImage,
        BackgroundPattern.LilacSketches, BackgroundPattern.Cats, BackgroundPattern.ColorDoodles,
        BackgroundPattern.Instruments, BackgroundPattern.DarkFoliage, BackgroundPattern.TealGeometry,
        BackgroundPattern.MicroDoodles -> Unit
        BackgroundPattern.Music -> drawMusicTile(ink)
        BackgroundPattern.Dots -> {
            for (row in 0..3) for (column in 0..3) {
                val x = column * 24f + if (row % 2 == 0) 6f else 18f
                drawCircle(ink, 1.55f, Offset(x, row * 24f + 12f))
            }
        }
        BackgroundPattern.Records -> {
            for (row in 0..1) for (column in 0..1) {
                val center = Offset(column * 48f + if (row == 0) 12f else 36f, row * 48f + 24f)
                for (radius in listOf(4f, 7f, 10f)) drawCircle(ink, radius, center, style = outline)
                drawCircle(ink, 1.15f, center)
            }
        }
        BackgroundPattern.Bricks -> {
            for (row in 0..7) for (column in -1..3) {
                val x = column * 24f + if (row % 2 == 0) 4f else 16f
                val color = ink.copy(alpha = ink.alpha * if (row % 3 == 0) 0.65f else 1f)
                drawRoundRect(color, Offset(x, row * 12f + 5f), Size(13f, 2.4f), CornerRadius(1.2f))
            }
        }
        BackgroundPattern.Weave -> {
            for (row in 0..3) for (column in 0..3) {
                val x = column * 24f + 12f
                val y = row * 24f + 12f
                for (shift in listOf(-1.6f, 1.6f)) {
                    if ((row + column) % 2 == 0) drawLine(ink, Offset(x - 5f, y + shift), Offset(x + 5f, y + shift), 0.9f)
                    else drawLine(ink, Offset(x + shift, y - 5f), Offset(x + shift, y + 5f), 0.9f)
                }
            }
        }
        BackgroundPattern.Hexagons -> {
            for (row in 0..3) for (column in 0..2) {
                val x = column * 32f + if (row % 2 == 0) 8f else 24f
                val y = row * 24f + 12f
                val path = Path().apply {
                    moveTo(x + 7f, y)
                    for (vertex in 1..5) {
                        val angle = vertex * PI / 3
                        lineTo(x + 7f * cos(angle).toFloat(), y + 7f * sin(angle).toFloat())
                    }
                    close()
                }
                drawPath(path, ink, style = outline)
            }
        }
        BackgroundPattern.Pixels -> {
            val random = Random(7)
            for (row in 0..7) for (column in 0..7) {
                if (random.nextInt(5) != 0) {
                    val extent = 1.1f + random.nextFloat() * 1.25f
                    val color = ink.copy(alpha = ink.alpha * (0.45f + random.nextFloat() * 0.55f))
                    val x = column * 12f + 2f + random.nextFloat() * 7f
                    val y = row * 12f + 2f + random.nextFloat() * 7f
                    drawRect(color, Offset(x, y), Size(extent, extent))
                }
            }
        }
        BackgroundPattern.Equalizer -> {
            for (row in 0..3) for (column in 0..2) {
                val x = column * 32f + if (row % 2 == 0) 8f else 24f
                val y = row * 24f + 12f
                translate(x, y) { drawEqualizer(ink) }
            }
        }
        BackgroundPattern.Diamonds -> {
            for (row in 0..5) for (column in 0..5) {
                val x = column * 16f + 8f
                val y = row * 16f + 8f
                val path = Path().apply {
                    moveTo(x, y - 3.8f)
                    lineTo(x + 3.8f, y)
                    lineTo(x, y + 3.8f)
                    lineTo(x - 3.8f, y)
                    close()
                }
                if ((row + column) % 2 == 0) drawPath(path, ink, style = outline)
                else drawPath(path, ink.copy(alpha = ink.alpha * 0.65f))
            }
        }
        BackgroundPattern.Contours -> {
            for (row in -2..9) {
                val path = Path()
                val phase = row * PI / 4
                for (step in 0..48) {
                    val x = step * 2f
                    val angle = x * 2 * PI / PatternSize
                    val y = row * 12f + (sin(angle + phase) * 6 + sin(2 * angle - phase) * 3).toFloat()
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, ink, style = Stroke(0.45f))
            }
        }
        BackgroundPattern.VinylGrooves -> {
            val centers = listOf(Offset.Zero, Offset(96f, 0f), Offset(0f, 96f), Offset(96f, 96f), Offset(48f, 48f))
            for (center in centers) for (radius in 14..34 step 4) {
                drawCircle(ink, radius.toFloat(), center, style = Stroke(0.5f))
            }
        }
    }
}

private fun DrawScope.drawEqualizer(ink: Color) {
    val heights = listOf(3f, 5f, 8f, 6f)
    heights.forEachIndexed { index, height ->
        drawRoundRect(ink, Offset(-6f + index * 3.4f, 4f - height), Size(1.9f, height), CornerRadius(0.95f))
    }
}

private fun DrawScope.drawMusicTile(ink: Color) {
    val stroke = Stroke(width = 0.9f, cap = StrokeCap.Round)
    translate(14f, 20f) {
        rotate(-12f, pivot = Offset.Zero) {
            drawArc(ink, 180f, 180f, useCenter = false, Offset(-7f, -7f), Size(14f, 14f), style = stroke)
            drawRoundRect(ink, Offset(-7f, -0.5f), Size(3f, 5.5f), CornerRadius(1.3f), style = stroke)
            drawRoundRect(ink, Offset(4f, -0.5f), Size(3f, 5.5f), CornerRadius(1.3f), style = stroke)
        }
    }
    translate(47f, 13f) {
        rotate(10f, pivot = Offset.Zero) {
            drawRoundRect(ink, Offset(-7f, -4f), Size(14f, 8f), CornerRadius(1.4f), style = stroke)
            drawCircle(ink, 1.4f, Offset(-3.2f, -0.4f), style = stroke)
            drawCircle(ink, 1.4f, Offset(3.2f, -0.4f), style = stroke)
            drawLine(ink, Offset(-3f, 2.2f), Offset(3f, 2.2f), 0.8f)
        }
    }
    val record = Offset(78f, 28f)
    drawCircle(ink, 7.2f, record, style = stroke)
    drawCircle(ink, 4.5f, record, style = stroke)
    drawCircle(ink, 1f, record)
    translate(30f, 69f) {
        drawOval(ink, Offset(-5f, 1f), Size(5.5f, 3.8f), style = stroke)
        drawLine(ink, Offset(0.5f, 3f), Offset(0.5f, -7f), strokeWidth = 0.9f)
        drawLine(ink, Offset(0f, -7f), Offset(5f, -5.3f), strokeWidth = 0.9f)
    }
    translate(65f, 60f) { drawEqualizer(ink) }
    translate(87f, 80f) {
        rotate(28f, pivot = Offset.Zero) {
            drawRoundRect(ink, Offset(-2.6f, -6f), Size(5.2f, 8.5f), CornerRadius(2.6f), style = stroke)
            drawArc(ink, 0f, 180f, useCenter = false, Offset(-4.5f, -4f), Size(9f, 9f), style = stroke)
            drawLine(ink, Offset(0f, 5f), Offset(0f, 7.5f), 0.9f)
        }
    }
}

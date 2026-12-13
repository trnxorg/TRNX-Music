package io.github.audiz.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackgroundColorTest {
    @Test fun trueBlackByDefaultWithOriginalThemeAvailable() {
        val accent = AppAccentColor.PURPLE
        val black = buildAppColorScheme(true, accent, AppBackgroundColor.fromKey(null))
        assertEquals(Color.Black, black.background)
        assertEquals(Color.Black, black.surface)
        assertEquals(Color.White, AppBackgroundColor.MONO.color(false))
        val original = buildAppColorScheme(true, accent, AppBackgroundColor.fromKey("theme"))
        assertTrue(original.background != black.background)
        assertEquals(original.primary, black.primary)
        assertEquals(BackgroundPattern.CustomImage, BackgroundPattern.fromKey("custom_image"))
    }

    @Test fun savedSwatchesKeepReadableTextInBothThemes() {
        for (shade in AppBackgroundColor.entries) {
            assertEquals(shade, AppBackgroundColor.fromKey(shade.key))
            for (dark in listOf(true, false)) {
                val scheme = buildAppColorScheme(dark, AppAccentColor.PURPLE, shade)
                val bg = scheme.background.luminance()
                val fg = scheme.onBackground.luminance()
                assertTrue((maxOf(bg, fg) + 0.05f) / (minOf(bg, fg) + 0.05f) > 4.5f)
            }
        }
    }
}

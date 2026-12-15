package org.trnx.music.handheld

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// A glyph's advance includes side bearings. Especially in L1/R1 the visible ink
// ends well before the advance, so center the ink against the actual badge bounds.
@Composable
internal actual fun ButtonLabel(label: String, color: Color) {
    val density = LocalDensity.current
    val paint = remember(color, density) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = with(density) { 11.sp.toPx().coerceAtMost(12.dp.toPx()) }
            this.color = color.toArgb()
        }
    }
    val ink = remember(label, paint) {
        Rect().also { paint.getTextBounds(label, 0, label.length, it) }
    }
    val width = with(density) { (ink.width().toDp() + 8.dp).coerceAtLeast(18.dp) }
    Canvas(Modifier.size(width, 18.dp).semantics { contentDescription = label }) {
        drawContext.canvas.nativeCanvas.drawText(
            label, center.x - ink.exactCenterX(), center.y - ink.exactCenterY(), paint,
        )
    }
}

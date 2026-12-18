package io.github.audiz.ui

import android.graphics.Rect
import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView

// With adjustPan, a keyboard can cover the bottom of the window without resizing
// the Compose root or contributing an IME inset. Measure only while the list is open.
@Composable
internal actual fun visibleSearchBottom(defaultBottom: Int): Int {
    val view = LocalView.current
    val frame = remember(view) { Rect() }
    val location = remember(view) { IntArray(2) }
    fun measure(): Int {
        view.getWindowVisibleDisplayFrame(frame)
        view.getLocationOnScreen(location)
        val screenY = location[1]
        view.getLocationInWindow(location)
        return frame.bottom - screenY + location[1]
    }
    var bottom by remember(view) { mutableIntStateOf(measure()) }
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnGlobalLayoutListener { bottom = measure() }
        observer.addOnGlobalLayoutListener(listener)
        onDispose { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
    return minOf(bottom, defaultBottom)
}

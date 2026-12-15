package io.github.audiz.ui

import android.media.AudioManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import org.trnx.music.handheld.adjustMediaVolume

@Composable
actual fun DesktopVolumeControl(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier,
    buttonSize: Dp,
    bottomPlayerPadding: Dp,
    hoverDelayMs: Long,
    shuffleIconSize: Dp?,
) {
    val context = LocalContext.current
    Box(
        modifier = modifier.size(buttonSize).clickable(role = Role.Button) {
            context.adjustMediaVolume(AudioManager.ADJUST_SAME)
        },
        contentAlignment = Alignment.Center,
    ) {
        VolumeButtonIcon(
            icon = Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = "Громкость мультимедиа",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            buttonSize = buttonSize,
            shuffleIconSize = shuffleIconSize,
        )
    }
}

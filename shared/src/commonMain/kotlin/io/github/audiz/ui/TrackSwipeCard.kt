package io.github.audiz.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.audiz.models.FullTrackInfo

@Composable
internal fun rememberTrackSwipeCover(
    track: FullTrackInfo?,
    findLocalFile: suspend (FullTrackInfo) -> String?,
): State<ImageBitmap?> = key(track?.id, track?.coverUri) {
    produceState<ImageBitmap?>(null) {
        if (track != null) {
            val localCover = findLocalFile(track)?.let { CoverImageLoader.loadTrackThumbnail("local:$it", 600) }
            value = localCover ?: track.coverUri?.let { CoverImageLoader.loadTrackThumbnail(it, 600) }
        }
    }
}

@Composable
internal fun TrackSwipeCover(cover: ImageBitmap?, isWaitingForTrack: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        when {
            cover != null -> Image(cover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            isWaitingForTrack -> CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 2.dp)
            else -> Icon(Icons.Filled.MusicNote, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

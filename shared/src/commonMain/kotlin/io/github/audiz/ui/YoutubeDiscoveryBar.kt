package io.github.audiz.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import io.github.audiz.SearchViewModel
import io.github.audiz.YtmLikesStore
import io.github.audiz.fckcensor.YtmCatalog

@Composable
internal fun YoutubeDiscoveryBar(viewModel: SearchViewModel) {
    val current = viewModel.playerTrackId?.takeIf { YtmCatalog.isYtmTrackId(it) }
    val liked = YtmLikesStore.tracks.firstOrNull()
    val id = current ?: liked?.let { "ytm:${it.videoId}" }
    val title = if (current != null) viewModel.playerTrackTitle else liked?.title.orEmpty()
    Row(Modifier.fillMaxWidth()) {
        TextButton(onClick = viewModel::youtubeReleases) { Text("Новинки") }
        if (id != null && title.isNotBlank()) {
            TextButton(onClick = { viewModel.youtubeRadio(id, title) }, modifier = Modifier.weight(1f, fill = false)) {
                Text("Радио · $title", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

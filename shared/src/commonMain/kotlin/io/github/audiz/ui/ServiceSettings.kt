package io.github.audiz.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.audiz.search.MusicServices
import io.github.audiz.search.forEachSearchRow
import io.github.audiz.search.SearchSource
import io.github.audiz.search.ServiceSelection
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import yandexmusicdownloader.shared.generated.resources.*

internal val SearchSource.monoLogo: DrawableResource get() = when (this) {
    SearchSource.YANDEX -> Res.drawable.mono_yandex_music
    SearchSource.DEEZER -> Res.drawable.mono_deezer
    SearchSource.YOUTUBE_MUSIC -> Res.drawable.mono_youtube_music
    SearchSource.YOUTUBE_VIDEO -> Res.drawable.mono_youtube
    SearchSource.SOUNDCLOUD -> Res.drawable.mono_soundcloud
    SearchSource.SPOTIFY -> Res.drawable.mono_spotify
    SearchSource.LOCAL -> Res.drawable.source_local
}

@Composable
internal fun ServiceLogo(logo: DrawableResource) {
    Image(painterResource(logo), contentDescription = null, modifier = Modifier.size(24.dp))
}

@Composable
internal fun ServiceSettings(onChanged: () -> Unit) {
    val selection = MusicServices.current
    val available = MusicServices.available
    val single = MusicServices.enabled.singleOrNull()
    fun applySelection(next: ServiceSelection) {
        MusicServices.save(next)
        onChanged()
    }
    Text("Выберите каталоги для поиска и подбора других версий.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    available.forEachSearchRow(showTorrents = true, torrentRow = {
        ServiceRow("Торренты", Res.drawable.mono_rutracker, selection.torrents) {
            applySelection(selection.copy(torrents = it))
        }
    }) { source ->
        ServiceRow(source.label, source.monoLogo, source in selection, source != single) {
            applySelection(selection.withSource(source, it, available))
        }
    }
}

@Composable
private fun ServiceRow(
    title: String, logo: DrawableResource, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ServiceLogo(logo)
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
    }
}

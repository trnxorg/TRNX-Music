package io.github.audiz.ui.playlists

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.audiz.SearchViewModel
import io.github.audiz.models.ArtistAlbumBrief
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.ui.LikeHeart

/**
 * Вкладки раздела «Любимые»: исполнители и альбомы, лайкнутые на Яндекс Музыке.
 * Данные подгружаются из API (users/{uid}/likes/artists|albums); сердечко
 * снимает лайк (удаляет из списка на Яндексе и здесь).
 */
@Composable
fun FavoritesArtistsTab(
    viewModel: SearchViewModel,
    onOpenArtist: (artistId: String, artistName: String) -> Unit,
) {
    LaunchedEffect(Unit) { viewModel.loadFavoritesTabs() }
    Box(modifier = Modifier.fillMaxSize()) {
        when {
            viewModel.favoritesLoading && viewModel.favoriteArtists.isEmpty() ->
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            viewModel.favoriteArtists.isEmpty() ->
                Text(
                    text = "Пока пусто. Поставь сердечко у исполнителя в поиске — он появится здесь.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    viewModel.favoriteArtists,
                    key = { index, artist -> "favorite_artist_${artist.id}_$index" },
                ) { _, artist ->
                    FavoriteArtistRow(
                        artist = artist,
                        onOpen = { onOpenArtist(artist.id.toString(), artist.name) },
                        onUnlike = { viewModel.toggleArtistLike(artist.id, artist.name) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteArtistRow(artist: FullArtistInfo, onOpen: () -> Unit, onUnlike: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(40.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                .padding(8.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LikeHeart(liked = true, contentDescription = "Убрать из любимых", onClick = onUnlike)
    }
}

@Composable
fun FavoritesAlbumsTab(
    viewModel: SearchViewModel,
    onOpenAlbum: (albumId: Long, albumTitle: String) -> Unit,
) {
    LaunchedEffect(Unit) { viewModel.loadFavoritesTabs() }
    Box(modifier = Modifier.fillMaxSize()) {
        when {
            viewModel.favoritesLoading && viewModel.favoriteAlbums.isEmpty() ->
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            viewModel.favoriteAlbums.isEmpty() ->
                Text(
                    text = "Пока пусто. Поставь сердечко у альбома в поиске — он появится здесь.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    viewModel.favoriteAlbums,
                    key = { index, album -> "favorite_album_${album.id}_$index" },
                ) { _, album ->
                    FavoriteAlbumRow(
                        album = album,
                        onOpen = { onOpenAlbum(album.id, album.title) },
                        onUnlike = { viewModel.toggleAlbumLike(album) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteAlbumRow(album: ArtistAlbumBrief, onOpen: () -> Unit, onUnlike: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Album,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(40.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                .padding(8.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    album.year?.takeIf { it > 0 }?.toString(),
                    if (album.trackCount > 0) "${album.trackCount} треков" else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        LikeHeart(liked = true, contentDescription = "Убрать из любимых", onClick = onUnlike)
    }
}

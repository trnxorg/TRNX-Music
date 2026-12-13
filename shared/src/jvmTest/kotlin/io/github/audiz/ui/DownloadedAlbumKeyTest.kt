package io.github.audiz.ui

import io.github.audiz.models.ArtistAlbumBrief
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class DownloadedAlbumKeyTest {
    @Test
    fun localAlbumsWithZeroIdsHaveDistinctStableKeys() {
        val first = ArtistAlbumBrief(id = 0L, title = "Первый", artistName = "Исполнитель")
        val second = ArtistAlbumBrief(id = 0L, title = "Второй", artistName = "Исполнитель")

        val keys = listOf(first, second).map(::artistAlbumListKey)

        assertNotEquals(keys[0], keys[1])
        assertEquals(2, keys.distinct().size)
        assertEquals(keys, listOf(first, second).map(::artistAlbumListKey))
    }

    @Test
    fun catalogAlbumKeysRemainBasedOnCatalogId() {
        val album = ArtistAlbumBrief(id = 123L, title = "Альбом", artistName = "Исполнитель")
        assertEquals("catalog:123", artistAlbumListKey(album))
    }
}

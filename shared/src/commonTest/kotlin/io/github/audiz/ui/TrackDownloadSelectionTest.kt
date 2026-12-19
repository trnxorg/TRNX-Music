package io.github.audiz.ui

import io.github.audiz.download.canUseBatchLink
import io.github.audiz.models.FullTrackInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackDownloadSelectionTest {
    private val tracks = listOf(
        "yt:abcdefghijk", "ytm:abcdefghijk", "spotify:track:0VjIjW4GlUZAMYd2vXMi3b",
        "sc:100", "100:101", "dz:100", "100", "local:/Music/file.mp3",
    ).map { FullTrackInfo(id = it, title = "Song") }

    @Test
    fun rangeSelectsAvailableTracksInListOrderAndCountsAliasesOnce() {
        val selection = TrackDownloadSelection()
        selection.open()
        selection.range(tracks, 7, 0, true)
        val rows = listOf(0, 3, 4, 5, 7).map { tracks[it] }
        assertEquals(rows, selection.selected(tracks))
        selection.toggle(tracks[1])
        assertEquals(rows.drop(1), selection.selected(tracks))
        selection.range(tracks, 4, 6, false)
        assertEquals(listOf(tracks[3], tracks[7]), selection.selected(tracks))
        selection.close()
        assertFalse(selection.active)
        assertTrue(selection.selected(tracks).isEmpty())
    }

    @Test
    fun firstGroupSkipsSpotifyAndDuplicateVideos() {
        val selection = TrackDownloadSelection()
        selection.first(tracks, 3)
        assertEquals(listOf(tracks[0], tracks[3], tracks[4]), selection.selected(tracks))
    }

    @Test
    fun neverAsksYandexForExternalOrLocalDownloads() {
        for (i in listOf(0, 1, 2, 3, 5, 7)) assertFalse(canUseBatchLink(tracks[i].id))
    }
}

package io.github.audiz

import io.github.audiz.api.MusicRepository
import io.github.audiz.download.DownloadManager
import io.github.audiz.models.FullArtistInfo
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.playlist.PlaylistManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PlaylistDownloadSyncTest {

    private fun createFixture(): Triple<File, DownloadManager, PlaylistManager> {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val tempDir = java.nio.file.Files.createTempDirectory("playlist_download_sync_test").toFile()
        val repo = MusicRepository()
        val downloadManager = DownloadManager(
            scope = scope,
            repository = repo,
            getMusicStoragePath = { tempDir.absolutePath },
            getSelectedQuality = { "2" },
            getPlayingTrackId = { null },
            getPlayingTrackTitle = { "" },
            getPlayingArtistName = { "" },
            getPlayingFilePath = { null }
        )
        val playlistManager = PlaylistManager(
            scope = scope,
            repository = repo,
            getMusicStoragePath = { tempDir.absolutePath },
            getAccessToken = { "" },
            downloadManager = downloadManager
        )
        return Triple(tempDir, downloadManager, playlistManager)
    }

    private suspend fun waitForDownloadFinish(pm: PlaylistManager) {
        var attempts = 0
        while (pm.activeDownloadProgress != null && attempts < 100) {
            delay(20)
            attempts++
        }
    }

    @Test
    fun reusesSameLocalPlaylistWithoutOverwritingOrDuplicatingTracks() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val hqArtistDir = File(tempDir, "HQ/ArtistA").apply { mkdirs() }
            val file1 = File(hqArtistDir, "ArtistA — Song One.mp3").apply {
                writeBytes("original_content_1".toByteArray())
            }
            val file2 = File(hqArtistDir, "ArtistA — Song Two.mp3").apply {
                writeBytes("original_content_2".toByteArray())
            }
            dm.localTrackResolver.invalidateCache()

            val track1 = FullTrackInfo(
                id = "101",
                title = "Song One",
                artists = listOf(FullArtistInfo(1L, "ArtistA"))
            )
            val track2 = FullTrackInfo(
                id = "102",
                title = "Song Two",
                artists = listOf(FullArtistInfo(1L, "ArtistA"))
            )

            // 1. Первое скачивание «Мне нравится» с 1 треком
            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("101"),
                knownTracks = listOf(track1),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(1, pm.localPlaylists.size)
            val created = pm.localPlaylists.first()
            assertEquals("Мне нравится", created.title)
            assertEquals("likes", created.sourceKey)
            assertEquals(listOf(file1.absolutePath), created.trackPaths)
            assertEquals("original_content_1", file1.readText())

            // 2. Переименовываем локальный плейлист и повторно скачиваем «Мне нравится» с 2 треками
            pm.renameLocalPlaylist(created.id, "Мои сохранённые лайки")
            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("101", "102"),
                knownTracks = listOf(track1, track2),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            // Должен обновиться тот же плейлист, без дубликата плейлиста и без дубликата треков
            assertEquals(1, pm.localPlaylists.size)
            val updated = pm.localPlaylists.first()
            assertEquals(created.id, updated.id)
            assertEquals("Мои сохранённые лайки", updated.title)
            assertEquals(listOf(file1.absolutePath, file2.absolutePath), updated.trackPaths)
            assertEquals("original_content_1", file1.readText())
            assertEquals("original_content_2", file2.readText())

            // 3. Пользователь удаляет локальный плейлист (без удаления файлов) и снова скачивает
            pm.deleteLocalPlaylist(updated.id, deleteDownloadedTracks = false)
            assertTrue(pm.localPlaylists.isEmpty())

            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("101", "102"),
                knownTracks = listOf(track1, track2),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(1, pm.localPlaylists.size)
            val recreated = pm.localPlaylists.first()
            assertNotEquals(created.id, recreated.id)
            assertEquals("Мне нравится", recreated.title)
            assertEquals("likes", recreated.sourceKey)
            assertEquals(listOf(file1.absolutePath, file2.absolutePath), recreated.trackPaths)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun keepsDistinctVersionsAndTrackIdSuffixedDuplicatesInLocalPlaylist() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val lqTiesto = File(tempDir, "LQ/Tiësto").apply { mkdirs() }
            val mixFile = File(lqTiesto, "Tiësto — Just Be (Antillas Club Mix).m4a").apply { writeText("mix") }
            val radioFile = File(lqTiesto, "Tiësto — Just Be (Radio Edit).m4a").apply { writeText("radio") }

            val lqRammstein = File(tempDir, "LQ/Rammstein").apply { mkdirs() }
            val ohneDich1 = File(lqRammstein, "Rammstein — Ohne Dich.m4a").apply { writeText("v1") }
            val ohneDich2 = File(lqRammstein, "Rammstein — Ohne Dich [55555].m4a").apply { writeText("v2") }
            dm.localTrackResolver.invalidateCache()

            val tracks = listOf(
                FullTrackInfo(
                    id = "37993474",
                    title = "Just Be",
                    version = "Antillas Club Mix",
                    artists = listOf(FullArtistInfo(1L, "Tiësto"))
                ),
                FullTrackInfo(
                    id = "38535179",
                    title = "Just Be",
                    version = "Radio Edit",
                    artists = listOf(FullArtistInfo(1L, "Tiësto"))
                ),
                FullTrackInfo(
                    id = "51400683",
                    title = "Ohne Dich",
                    artists = listOf(FullArtistInfo(2L, "Rammstein"))
                ),
                FullTrackInfo(
                    id = "55555",
                    title = "Ohne Dich",
                    artists = listOf(FullArtistInfo(2L, "Rammstein"))
                )
            )

            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = tracks.map { it.id },
                knownTracks = tracks,
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(1, pm.localPlaylists.size)
            val saved = pm.localPlaylists.first()
            assertEquals(
                listOf(
                    mixFile.absolutePath,
                    radioFile.absolutePath,
                    ohneDich1.absolutePath,
                    ohneDich2.absolutePath
                ),
                saved.trackPaths
            )
            assertEquals(null, pm.lastDownloadReport)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun recordsFailedTracksInDownloadReport() = runBlocking {
        val (tempDir, _, pm) = createFixture()
        try {
            pm.downloadTrackListToLocal(
                title = "Тест",
                trackIds = listOf("local:/nonexistent/missing_track.m4a"),
                sourceKey = "test_missing"
            )
            waitForDownloadFinish(pm)

            val report = pm.lastDownloadReport
            assertTrue(report != null)
            assertEquals(1, report.failedTracks.size)
            assertEquals("missing_track.m4a", report.failedTracks.first().title)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun preservesExactSourceOrderOnResyncAndKeepsManualTracksAtEnd() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val hqDir = File(tempDir, "HQ/Band").apply { mkdirs() }
            val fileA = File(hqDir, "Band — Track A.m4a").apply { writeText("a") }
            val fileB = File(hqDir, "Band — Track B.m4a").apply { writeText("b") }
            val fileC = File(hqDir, "Band — Track C.m4a").apply { writeText("c") }
            val manualFile = File(hqDir, "Band — Manual Extra.m4a").apply { writeText("m") }
            dm.localTrackResolver.invalidateCache()

            val trackA = FullTrackInfo(id = "1", title = "Track A", artists = listOf(FullArtistInfo(1L, "Band")))
            val trackB = FullTrackInfo(id = "2", title = "Track B", artists = listOf(FullArtistInfo(1L, "Band")))
            val trackC = FullTrackInfo(id = "3", title = "Track C", artists = listOf(FullArtistInfo(1L, "Band")))

            // 1. Первичное скачивание [B, C]
            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("2", "3"),
                knownTracks = listOf(trackB, trackC),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            // 2. Пользователь вручную добавил локальный трек в плейлист
            val existing = pm.localPlaylists.first()
            pm.localPlaylists[0] = existing.copy(trackPaths = existing.trackPaths + manualFile.absolutePath)

            // 3. В Яндексе появился новый лайк A в начале и поменялся порядок: [A, C, B]
            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("1", "3", "2"),
                knownTracks = listOf(trackA, trackC, trackB),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(
                listOf(
                    fileA.absolutePath,
                    fileC.absolutePath,
                    fileB.absolutePath,
                    manualFile.absolutePath
                ),
                pm.localPlaylists.first().trackPaths
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun reusesLegacyUnversionedFileForVersionedTrackWithoutDuplication() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val lqQueen = File(tempDir, "LQ/Queen").apply { mkdirs() }
            val legacyFile = File(lqQueen, "Queen — You Don't Fool Me.m4a").apply { writeText("legacy") }
            dm.localTrackResolver.invalidateCache()

            val track = FullTrackInfo(
                id = "777",
                title = "You Don't Fool Me",
                version = "Remastered 2011",
                artists = listOf(FullArtistInfo(1L, "Queen"))
            )

            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("777"),
                knownTracks = listOf(track),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(1, pm.localPlaylists.size)
            assertEquals(listOf(legacyFile.absolutePath), pm.localPlaylists.first().trackPaths)
            assertEquals(null, pm.lastDownloadReport)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun removesSupersededLegacyDuplicatesWhenVersionedFileAlreadyExists() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val lqEnigma = File(tempDir, "LQ/Enigma").apply { mkdirs() }
            val legacyFile = File(lqEnigma, "Enigma — Sadeness.m4a").apply { writeText("old") }
            val versionedFile = File(lqEnigma, "Enigma — Sadeness (Part I).m4a").apply { writeText("new") }
            val manualFile = File(lqEnigma, "Enigma — Manual Track.m4a").apply { writeText("manual") }
            dm.localTrackResolver.invalidateCache()

            val created = pm.createLocalPlaylist(title = "Мне нравится", sourceKey = "likes")
            pm.localPlaylists[0] = created.copy(
                trackPaths = listOf(versionedFile.absolutePath, legacyFile.absolutePath, manualFile.absolutePath)
            )

            val track = FullTrackInfo(
                id = "888",
                title = "Sadeness",
                version = "Part I",
                artists = listOf(FullArtistInfo(2L, "Enigma"))
            )

            pm.downloadTrackListToLocal(
                title = "Мне нравится",
                trackIds = listOf("888"),
                knownTracks = listOf(track),
                sourceKey = "likes"
            )
            waitForDownloadFinish(pm)

            assertEquals(
                listOf(versionedFile.absolutePath, manualFile.absolutePath),
                pm.localPlaylists.first().trackPaths
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun preservesMultipleExternalTracksWithoutPrefixCollision() = runBlocking {
        val (tempDir, dm, pm) = createFixture()
        try {
            val ytDir = File(tempDir, "YouTube/Band").apply { mkdirs() }
            val tracks = (1..38).map { index ->
                val title = "Track $index"
                File(ytDir, "Band — $title.m4a").writeBytes("audio_$index".toByteArray())
                FullTrackInfo(
                    id = "yt:vid_$index",
                    title = title,
                    artists = listOf(FullArtistInfo(0L, "Band")),
                )
            }
            dm.localTrackResolver.invalidateCache()

            pm.downloadTrackListToLocal(
                title = "YouTube Band",
                trackIds = tracks.map { it.id },
                knownTracks = tracks,
                sourceKey = "yt_artist_band",
            )
            waitForDownloadFinish(pm)

            assertEquals(1, pm.localPlaylists.size)
            assertEquals(38, pm.localPlaylists.first().trackPaths.size)
            val initial = pm.localPlaylists.first().trackPaths
            assertEquals(38, initial.distinct().size)
            val chosen = listOf(tracks.last(), tracks[10])
            pm.downloadTrackListToLocal(
                title = "YouTube Band",
                sourceKey = "yt_artist_band",
                trackIds = chosen.map { it.id },
                knownTracks = chosen,
                selectionOnly = true,
            )
            waitForDownloadFinish(pm)
            assertEquals(initial, pm.localPlaylists.single().trackPaths)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun publicationKeysKeepServiceAndLocalIds() {
        assertEquals("12345", "12345:6789".publicationKey())
        assertEquals("ytm:abc123", "yt:abc123".publicationKey())
        assertEquals("ytm:abc123", "yt:abc123:0".publicationKey())
        assertEquals("sc:987654", "sc:987654".publicationKey())
        assertEquals(
            "C:\\Music\\song.mp3",
            "local:C:\\Music\\song.mp3".publicationKey(),
        )
    }
}

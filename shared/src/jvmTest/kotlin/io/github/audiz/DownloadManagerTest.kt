package io.github.audiz

import io.github.audiz.api.MusicRepository
import io.github.audiz.player.DownloadPlatform
import io.github.audiz.player.DownloadedAudioWriter
import io.github.audiz.player.LocalTrackResolver
import io.github.audiz.player.downloadKey
import io.github.audiz.download.DownloadManager
import io.github.audiz.download.withAudioExtension
import io.github.audiz.tracklist.buildDownloadedAlbums
import io.github.audiz.util.AudioMetadataTagger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadManagerTest {

    @Test
    fun listenedOnlyPolicyIsOptInAndDisablesImmediateRecordingAcrossRestarts() {
        val main = AppConfigKeys.RECORD_TO_DISK
        val listened = AppConfigKeys.RECORD_TO_DISK_ONLY_LISTENED
        val before = loadAppConfig(main)
        val beforeThreshold = loadAppConfig(listened)
        try {
            saveAppConfig(main, "true")
            saveAppConfig(listened, "")
            val first = createDownloadManager()
            assertTrue(first.recordImmediately)
            first.toggleRecordOnlyListened(true)
            val second = createDownloadManager()
            assertTrue(second.isRecordToDiskActive)
            assertTrue(second.isRecordOnlyListenedActive)
            assertFalse(second.recordImmediately)
            second.toggleRecordToDisk(false)
            assertFalse(second.recordImmediately)
            second.toggleRecordToDisk(true)
            assertFalse(second.recordImmediately)
            second.toggleRecordOnlyListened(false)
            assertTrue(second.recordImmediately)
        } finally {
            saveAppConfig(main, before.orEmpty())
            saveAppConfig(listened, beforeThreshold.orEmpty())
        }
    }

    @Test
    fun savedAudioUsesRealExtensionAndKeepsDotsInNames() {
        assertEquals("album/Artist feat. Artist.opus", withAudioExtension("album/Artist feat. Artist.mp3", "opus"))
        assertEquals("track.v2.m4a", withAudioExtension("track.v2", "m4a"))
        assertEquals("folder.m4a\\title.opus", withAudioExtension("folder.m4a\\title", "opus"))
        assertEquals("song.OPUS", withAudioExtension("song.OPUS", "opus"))
    }

    @Test
    fun deletingTheSelectedFileCanKeepPlaylistEntriesAndDoesNotFallBackToAnotherFile() = runBlocking {
        val directory = Files.createTempDirectory("exact_track_delete").toFile()
        try {
            val selected = File(directory, "selected.flac").apply { writeText("selected") }
            val otherCopy = File(directory, "HQ/Artist/Artist — Track.flac").apply {
                parentFile.mkdirs()
                writeText("other")
            }
            val deleteNotifications = mutableListOf<Boolean>()
            var finished = CompletableDeferred<Unit>()
            val manager = DownloadManager(
                scope = this,
                repository = MusicRepository(),
                getMusicStoragePath = { directory.absolutePath },
                getSelectedQuality = { "2" },
                getPlayingTrackId = { null },
                getPlayingTrackTitle = { "" },
                getPlayingArtistName = { "" },
                getPlayingFilePath = { null },
                onTrackDeleted = { _, _, removePlaylistEntries -> deleteNotifications.add(removePlaylistEntries) },
                onError = { finished.complete(Unit) }
            )

            manager.deleteTrack("123", "Track", "Artist", selected.absolutePath, removePlaylistEntries = false)
            withTimeout(5_000) { finished.await() }
            assertFalse(selected.exists())
            assertTrue(otherCopy.exists())
            assertEquals(listOf(false), deleteNotifications)

            finished = CompletableDeferred()
            manager.deleteTrack("123", "Track", "Artist", selected.absolutePath, removePlaylistEntries = false)
            withTimeout(5_000) { finished.await() }
            assertTrue(otherCopy.exists(), "The confirmed file no longer exists; no other copy should be deleted")
            assertEquals(listOf(false), deleteNotifications)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun albumSummarySeparatesNewDownloadsExistingFilesAndFailures() {
        val existingOnly = io.github.audiz.download.buildAlbumDownloadSummary(
            albumTitle = "Альбом",
            newlyDownloaded = 0,
            alreadyPresent = 9,
            failedTitles = emptyList(),
        )
        assertTrue(existingOnly.contains("новые загрузки не выполнялись"))
        assertTrue(existingOnly.contains("9 файлов уже были на диске"))

        val mixed = io.github.audiz.download.buildAlbumDownloadSummary(
            albumTitle = "Альбом",
            newlyDownloaded = 2,
            alreadyPresent = 6,
            failedTitles = listOf("Трек: HTTP 403"),
        )
        assertTrue(mixed.contains("скачано сейчас и проверено: 2"))
        assertTrue(mixed.contains("уже на диске и проверено: 6"))
        assertTrue(mixed.contains("ошибок: 1"))
        assertTrue(mixed.contains("HTTP 403"))
    }

    @Test
    fun albumDurationCheckRejectsPreviewAndAcceptsContainerPadding() {
        assertTrue(io.github.audiz.download.audioDurationMismatchError(180_000L, 30_000L) != null)
        assertTrue(io.github.audiz.download.audioDurationMismatchError(180_000L, 161_000L) != null)
        assertNull(io.github.audiz.download.audioDurationMismatchError(180_000L, 180_500L))
        assertNull(io.github.audiz.download.audioDurationMismatchError(180_000L, 162_000L))
        assertNull(io.github.audiz.download.audioDurationMismatchError(0L, 30_000L))
    }

    @Test
    fun existingFileWithWrongDurationIsNotDeletedOrCounted() = runBlocking {
        val directory = Files.createTempDirectory("album_duration_guard").toFile()
        try {
            val audio = File(directory, "preview.wav")
            val samples = 8_000
            fun Int.le(): ByteArray = byteArrayOf(toByte(), (this ushr 8).toByte(), (this ushr 16).toByte(), (this ushr 24).toByte())
            fun Short.le(): ByteArray = byteArrayOf(toByte(), (this.toInt() ushr 8).toByte())
            val header = java.io.ByteArrayOutputStream()
            header.write("RIFF".toByteArray()); header.write((36 + samples).le()); header.write("WAVE".toByteArray())
            header.write("fmt ".toByteArray()); header.write(16.le()); header.write(1.toShort().le())
            header.write(1.toShort().le()); header.write(8_000.le()); header.write(8_000.le())
            header.write(1.toShort().le()); header.write(8.toShort().le())
            header.write("data".toByteArray()); header.write(samples.le())
            audio.writeBytes(header.toByteArray() + ByteArray(samples))

            val manager = createDownloadManager(directory.absolutePath)
            val result = manager.ensureTrackFile(
                trackId = "local:${audio.absolutePath}",
                trackTitle = "Track",
                artistName = "Artist",
                expectedDurationMs = 180_000L,
            )

            assertTrue(result is io.github.audiz.download.TrackDownloadFailure)
            assertTrue(audio.exists())
            assertTrue(result.message.contains("Файл не удалён"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun albumRetriesOnlyTransientFailures() {
        assertTrue(io.github.audiz.download.isRetryableDownloadFailure("Обрыв скачивания на диапазоне 0-100"))
        assertTrue(io.github.audiz.download.isRetryableDownloadFailure("HTTP 503"))
        assertFalse(io.github.audiz.download.isRetryableDownloadFailure("HTTP 403: нет прав"))
        assertFalse(io.github.audiz.download.isRetryableDownloadFailure("TRACK_TOKEN отсутствует"))
        assertFalse(io.github.audiz.download.isRetryableDownloadFailure("Не распознан аудиоконтейнер"))
        assertFalse(io.github.audiz.download.isRetryableDownloadFailure("Недостаточно памяти"))
    }

    @Test
    fun savedTaggedAlbumTracksAreScannedAndGroupedIntoAnAlbum() {
        val directory = Files.createTempDirectory("saved_deezer_album").toFile()
        try {
            val artist = "Тестовый артист"
            val album = "Чёрная кассета"
            val titles = listOf("Первый трек", "Второй трек")

            titles.forEachIndexed { index, title ->
                val expectedDurationMs = 180_000L + index * 1_000L
                val tagged = AudioMetadataTagger.embedMetadata(
                    audioBytes = minimalFlac(expectedDurationMs),
                    extension = "flac",
                    title = title,
                    artist = artist,
                    album = album,
                    year = "2024",
                )
                val inspection = saveVerifiedTrackFile(
                    basePath = directory.absolutePath,
                    artist = artist,
                    fileName = "$artist — $title.flac",
                    bytes = tagged,
                )
                assertTrue(inspection.isValid, inspection.error)
                assertEquals(expectedDurationMs, inspection.durationMs)
                assertNull(
                    io.github.audiz.download.audioDurationMismatchError(
                        expectedDurationMs,
                        inspection.durationMs,
                    )
                )
            }

            val scanned = scanDownloadedTracks(directory.absolutePath)
            assertEquals(titles.toSet(), scanned.map { it.title }.toSet())
            assertTrue(scanned.all { it.artists.singleOrNull()?.name == artist })
            assertTrue(scanned.all { it.albums.singleOrNull()?.title == album })
            assertTrue(scanned.all { it.durationMs >= 180_000L })

            val albums = buildDownloadedAlbums(scanned)
            assertEquals(1, albums.size)
            assertEquals(album, albums.single().title)
            assertEquals(artist, albums.single().artistName)
            assertEquals(2, albums.single().trackCount)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun downloadsAreStoredByServiceAndFoundAfterRestartAtBothQualitySettings() {
        val folder = Files.createTempDirectory("platform_downloads").toFile()
        try {
            val resolver = LocalTrackResolver { folder.absolutePath }
            val writer = DownloadedAudioWriter(MusicRepository(), resolver) { null }
            val items = mapOf(
                "123:874" to "Яндекс Музыка",
                "dz:123" to "Deezer",
                "yt:abcdefghijk" to "YouTube",
                "ytm:123456789ab" to "YouTube Music",
                "sc:123" to "SoundCloud",
            )
            val saved = items.mapValues { (id, platform) ->
                val path = writer.savePrepared(id, "Artist", "Song", "flac", minimalFlac(180_000), downloadKey(id))
                assertEquals(File(folder, "$platform/Artist"), File(path).parentFile)
                assertEquals(path, resolver.getDownloadedTrackPathById(id))
                path
            }
            assertEquals(items.values.toSet(), folder.list().orEmpty().toSet())
            val fresh = LocalTrackResolver { folder.absolutePath }
            for ((id, path) in saved) {
                for (quality in listOf("1", "2")) {
                    assertEquals(path, fresh.findLocalTrackFile(id, "Artist", "Song", quality))
                }
            }
            assertEquals(saved.getValue("yt:abcdefghijk"), fresh.getDownloadedTrackPathById("ytm:abcdefghijk"))
            val scanned = scanDownloadedTracks(folder.absolutePath)
            assertEquals(items.size, scanned.size)
            assertTrue(buildDownloadedAlbums(scanned).isEmpty())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun aManualVersionUsesTheSelectedServiceAndPreservesThePublicationId() {
        val id = "913:312"
        assertEquals("SoundCloud", DownloadPlatform.of(id, "sc:42").folder)
        assertEquals("Deezer", DownloadPlatform.of(id, "dz:42").folder)
        assertEquals("YouTube", DownloadPlatform.of(id, "abcdefghijk").folder)
        assertEquals("Яндекс Музыка", DownloadPlatform.of(id, "orig").folder)
        assertEquals("Яндекс Музыка", DownloadPlatform.of("yt:abcdefghijk", "ym:7").folder)
        assertTrue(downloadKey(id, "dz:42")!!.startsWith("913@"))
        assertEquals(downloadKey("yt:abcdefghijk"), downloadKey("ytm:abcdefghijk"))
    }

    @Test
    fun storageFallbackPreservesEveryServiceDirectory() {
        val root = File("app").absoluteFile
        for (dir in DownloadPlatform.folders) {
            assertEquals(File(root, dir).absolutePath,
                selectStorageFallbackBase(File("external", dir).absolutePath, root.absolutePath, emptyList()))
        }
    }

    private fun minimalFlac(durationMs: Long): ByteArray {
        val sampleRate = 44_100L
        val totalSamples = durationMs * sampleRate / 1_000L
        val streamInfo = ByteArray(34)
        streamInfo[10] = (sampleRate ushr 12).toByte()
        streamInfo[11] = (sampleRate ushr 4).toByte()
        // 2 канала, 16 бит на sample; далее — 36-битное число samples.
        streamInfo[12] = (((sampleRate and 0x0FL) shl 4) or 0x02L).toByte()
        streamInfo[13] = (0xF0L or ((totalSamples ushr 32) and 0x0FL)).toByte()
        streamInfo[14] = (totalSamples ushr 24).toByte()
        streamInfo[15] = (totalSamples ushr 16).toByte()
        streamInfo[16] = (totalSamples ushr 8).toByte()
        streamInfo[17] = totalSamples.toByte()
        return byteArrayOf(
            'f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(),
            0x80.toByte(), 0x00, 0x00, 0x22,
        ) + streamInfo + byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 0x00, 0x00)
    }

    private fun createDownloadManager(storagePath: String = "/tmp"): DownloadManager {
        return DownloadManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = MusicRepository(),
            getMusicStoragePath = { storagePath },
            getSelectedQuality = { "1" },
            getPlayingTrackId = { null },
            getPlayingTrackTitle = { "" },
            getPlayingArtistName = { "" },
            getPlayingFilePath = { null }
        )
    }

    @Test
    fun incrementDownloadVersionInvalidatesNegativeLocalTrackCache() {
        val directory = Files.createTempDirectory("single_download_cache_refresh").toFile()
        try {
            val manager = createDownloadManager(directory.absolutePath)
            assertNull(manager.getDownloadedTrackPath("Artist", "Track"))

            val target = File(directory, "LQ/Artist/Artist — Track.flac")
            target.parentFile.mkdirs()
            target.writeBytes(minimalFlac(180_000L))
            assertNull(manager.getDownloadedTrackPath("Artist", "Track"), "The negative lookup should be cached before refresh")

            manager.incrementDownloadVersion()

            assertEquals(target, manager.getDownloadedTrackPath("Artist", "Track")?.let { File(it) })
            assertEquals(1, manager.downloadVersion)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun testSanitizeKeepSpaces() {
        val manager = createDownloadManager()
        val original = "AC/DC - Highway to Hell: Live*?\"<>|"
        val sanitized = manager.sanitizeKeepSpaces(original)
        assertEquals("AC_DC - Highway to Hell_ Live______", sanitized)
        assertTrue(sanitized.contains(" - Highway to Hell_ Live"))
    }

    @Test
    fun testInitialStateAndIncrementVersion() {
        val manager = createDownloadManager()
        assertFalse(manager.isTrackDownloading)
        assertNull(manager.downloadingTrackId)
        assertEquals(0, manager.downloadVersion)

        manager.incrementDownloadVersion()
        assertEquals(1, manager.downloadVersion)
    }

    @Test
    fun testIsTrackDownloadedWithTempDir() {
        val tempDir = Files.createTempDirectory("download_manager_test").toFile()
        try {
            val manager = createDownloadManager(tempDir.absolutePath)
            val artist = "Queen"
            val title = "Bohemian Rhapsody"

            assertFalse(manager.isTrackDownloaded(artist, title))

            val hqFolder = java.io.File(tempDir, "HQ")
            hqFolder.mkdirs()
            val fileName = "$artist — $title.m4a"
            saveTrackFile(hqFolder.absolutePath, artist, fileName, "dummy_audio".toByteArray())

            assertTrue(manager.isTrackDownloaded(artist, title))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}

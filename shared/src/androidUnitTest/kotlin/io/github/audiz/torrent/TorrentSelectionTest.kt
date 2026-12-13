package io.github.audiz.torrent

import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

class TorrentSelectionTest {
    private val first = TorrentAudioFile(2, "Album/CD 1/01.flac", 3)
    private val second = TorrentAudioFile(11, "Album/CD 2/01.flac", 3)
    private val third = TorrentAudioFile(15, "Album/CD 2/02.flac", 3)

    @Test
    fun browsingDiscsShortensLabelsWithoutChangingFilesOrMergingIdenticalNames() {
        val folders = discFolders(listOf(first, second, third))
        assertEquals(listOf("CD 1", "CD 2"), folders.keys.toList())
        assertEquals(listOf(11, 15), folders.getValue("CD 2").map { it.index })
        assertEquals("Album/CD 2/01.flac", folders.getValue("CD 2").first().path)
        val both = discFolders(listOf(first, first.copy(index = 17, path = "Another/CD 1/01.flac")))
        assertEquals(setOf("Album/CD 1", "Another/CD 1"), both.keys)
        assertEquals(setOf("", "Album/CD 1"), discFolders(listOf(first, third.copy(path = "single.flac"))).keys)
    }

    @Test
    fun matchesOnlyTrackNamesInAnOpenedDiscography() {
        val wanted = second.copy(path = "УННВ/Альбом/04. Дохлый_номер (Live).flac")
        val unrelated = third.copy(path = "УННВ/Дохлый номер/05. Другой.flac")
        assertEquals(listOf(wanted), matchingSongs(listOf(wanted, unrelated), "Дохлый номер"))
        assertTrue(matchingSongs(listOf(wanted), "номерок").isEmpty())
        assertTrue(matchingSongs(listOf(wanted), "").isEmpty())
    }

    @Test
    fun keepsOriginalIndicesAcrossFolderAndIndividualToggles() {
        val folder = listOf(second, third)
        val one = toggleFiles(emptySet(), listOf(second))
        assertEquals(setOf(11), one)
        val all = toggleFiles(one + first.index, folder)
        assertEquals(setOf(2, 11, 15), all)
        assertEquals(setOf(2), toggleFiles(all, folder))
        assertEquals(emptySet(), toggleFiles(all, listOf(first) + folder))
    }

    @Test
    fun onlyConfirmedIndicesAreSentToTheDownloaderAndSuccessIsRecordedOnce() = runBlocking {
        val hash = "1".repeat(40)
        val uri = "magnet:?xt=urn:btih:$hash"
        val downloaded = mutableListOf<Int>()
        val saved = mutableListOf<String>()
        val picker = TorrentPicker(this, { "/library" },
            contents = { listOf(first, second, third) },
            download = { _, _, file, batch ->
                assertEquals(setOf(11, 15), batch)
                downloaded.add(file.index)
                file != third
            },
            onSaved = { _, id, _, _ -> saved.add(id) },
        )
        picker.open(uri, "Album")
        yield()
        assertTrue(downloaded.isEmpty())
        assertIs<TorrentPicker.State.Choosing>(picker.state)
        picker.save(emptySet())
        assertIs<TorrentPicker.State.Choosing>(picker.state)
        picker.save(setOf(11, 15, 999))
        yield()
        assertEquals(listOf(11, 15), downloaded)
        assertEquals(listOf("torrent:$hash:11"), saved)
        assertTrue(assertIs<TorrentPicker.State.Finished>(picker.state).message.contains("1 из 2"))
        picker.close()
        assertNull(picker.state)
    }

    @Test
    fun rejectsInvalidEntries() {
        assertTrue(first.isSelectable())
        assertFalse(first.copy(index = -1).isSelectable())
        assertFalse(first.copy(size = 0).isSelectable())
        for (path in listOf("foo.m3u", "cover.jpg", "../01.mp3", "a/../b.mp3", "/bad.mp3",
                "a//b.flac", "C:/bad.mp3", "a\\b.mp3", "a\nb.mp3")) {
            assertFalse(first.copy(path = path).isSelectable(), path)
        }
    }

    @Test
    fun hashMatchesOnlyCompleteHexInfoHash() {
        val hash = "ABCDEF0123".repeat(4)
        assertEquals(hash.lowercase(), torrentHash("magnet:?dn=X&xt=urn:BTIH:$hash&tr=a"))
        assertNull(torrentHash("magnet:?xt=urn:btih:$hash" + "0"))
        assertNull(torrentHash("magnet:?dn=urn:btih:$hash"))
        assertNull(torrentHash("magnet:?xt=urn:btih:../abc"))
    }

    @Test
    fun publicationPreservesDiscAndExistingFile() = runBlocking {
        val root = Files.createTempDirectory("yam-publication").toFile()
        try {
            val source = File(root, "fixture")
            source.writeText("one")
            publishTorrentAudio(source, root, first)
            publishTorrentAudio(source, root, first)
            source.writeText("two")
            publishTorrentAudio(source, root, second)
            assertFailsWith<IllegalStateException> { publishTorrentAudio(source, root, first) }
            assertEquals("one", File(first.destination(root.path)).readText())
            assertEquals("two", File(second.destination(root.path)).readText())
            assertFailsWith<IllegalArgumentException> {
                publishTorrentAudio(source, root, first.copy(path = "../test.mp3"))
            }
            assertFalse(root.walkTopDown().any { it.name.endsWith(".part") || ".part." in it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun expiredSessionReturnsToLoginWithoutOpeningTheFileList() = runBlocking {
        var requested = false
        val picker = TorrentPicker(this, { "/library" },
            contents = { error("Unexpected metadata request") },
            onLoginRequired = { requested = true },
            onSaved = { _, _, _, _ -> error("Unexpected save") },
        )
        picker.open("", "Album") { throw TrackerLoginRequired() }
        yield()
        assertTrue(requested)
        assertTrue(picker.state == null)
    }
}
